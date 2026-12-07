#!/usr/bin/env python3
"""Bounded Linux-only dynamic synthesis of the existing fixed Voice Lab phrases."""
import argparse
import json
import math
import multiprocessing
import os
import platform
import resource
import statistics
import sys
import time
from importlib.metadata import version
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from core_voice_pack import CONFIG_SHA, MODEL_SHA, RATE, sha
from voice_lab import PHRASES

AUDITION_REV = "0e65c26a78e9a841beb05f417d0240aca74d38cb"
VERSIONS = {"piper-tts": "1.8.0", "numpy": "2.5.3"}
ORT_VERSIONS = ("1.32.0", "1.27.0")
PROFILE = dict(length_scale=1.0, noise_scale=0.667, noise_w_scale=0.8, volume=0.9)
MAX_MODEL_BYTES = 64 * 1024**2
MAX_CONFIG_BYTES = 16 * 1024
MAX_SAMPLES = RATE * 15
MAX_ADDRESS_SPACE = 2 * 1024**3
LOAD_TIMEOUT_S = 30
RENDER_TIMEOUT_S = 15


class SpikeError(Exception):
    """Fixed status codes from the host supervisor or renderer."""


def verified_config(model, config):
    try:
        if model.stat().st_size > MAX_MODEL_BYTES or config.stat().st_size > MAX_CONFIG_BYTES:
            raise SpikeError("model_or_config_size")
        if (sha(model), sha(config)) != (MODEL_SHA, CONFIG_SHA):
            raise SpikeError("model_or_config_hash")
    except OSError:
        raise SpikeError("model_or_config_unavailable") from None
    return json.loads(config.read_text(encoding="utf-8"))


def validate_pcm(data, rate, remaining):
    import numpy as np
    if rate != RATE or data.ndim != 1 or data.dtype != np.int16 or not 0 < data.size <= remaining:
        raise SpikeError("pcm_format_or_duration")
    if not np.any(data):
        raise SpikeError("pcm_silent")


def render(voice, settings, index):
    if type(index) is not int or not 0 <= index < len(PHRASES):
        raise SpikeError("unknown_fixture")
    phrase = PHRASES[index]
    if not 0 < len(phrase) <= 240:
        raise SpikeError("input_limit")
    start, cpu = time.perf_counter(), time.process_time()
    frames = 0
    for chunk in voice.synthesize(phrase, syn_config=settings):
        pcm = chunk.audio_int16_array
        try:
            validate_pcm(pcm, chunk.sample_rate, MAX_SAMPLES - frames)
            frames += pcm.size
        finally:
            pcm.fill(0)
            chunk.audio_float_array.fill(0)
    if frames == 0:
        raise SpikeError("pcm_empty")
    elapsed = time.perf_counter() - start
    return {"fixture": index + 1, "frames": frames, "render_ms": elapsed * 1000,
            "cpu_ms": (time.process_time() - cpu) * 1000, "rtf": elapsed / (frames / RATE)}


def limit_address_space():
    _, hard_limit = resource.getrlimit(resource.RLIMIT_AS)
    soft_limit = MAX_ADDRESS_SPACE if hard_limit == resource.RLIM_INFINITY else min(hard_limit, MAX_ADDRESS_SPACE)
    resource.setrlimit(resource.RLIMIT_AS, (soft_limit, hard_limit))


def renderer(connection, model, config, runtime):
    try:
        limit_address_space()
        start = time.perf_counter()
        data = verified_config(model, config)
        if any(version(package) != pin for package, pin in runtime.items()):
            raise SpikeError("runtime_version")

        import onnxruntime as ort
        from piper import PiperVoice, SynthesisConfig
        from piper.config import PiperConfig

        ort.disable_telemetry_events()
        options = ort.SessionOptions()
        options.intra_op_num_threads = options.inter_op_num_threads = 1
        options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
        session = ort.InferenceSession(str(model), sess_options=options, providers=["CPUExecutionProvider"])
        voice = PiperVoice(session=session, config=PiperConfig.from_dict(data), use_tashkeel=False)
        settings = SynthesisConfig(**PROFILE)
        connection.send(("ok", {"load_ms": (time.perf_counter() - start) * 1000}))
        while (index := connection.recv()) is not None:
            report = render(voice, settings, index)
            report["peak_rss_kib"] = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
            connection.send(("ok", report))
    except EOFError:
        pass
    except SpikeError as error:
        connection.send(("error", str(error)))
    except Exception:
        connection.send(("error", "renderer_failure"))
    finally:
        connection.close()


def pss_kib(pid):
    try:
        with Path(f"/proc/{pid}/smaps_rollup").open() as smaps:
            for line in smaps:
                if line.startswith("Pss:"):
                    return int(line.split()[1])
    except OSError:
        pass
    return None


class Worker:
    def __init__(self, target, *args):
        context = multiprocessing.get_context("spawn")
        self.pipe, child = context.Pipe()
        self.process = context.Process(target=target, args=(child, *args), daemon=True)
        self.peak_pss_kib = None
        try:
            self.process.start()
        except BaseException:
            self.pipe.close()
            raise
        finally:
            child.close()

    def __enter__(self):
        return self

    def __exit__(self, exc_type, *_):
        try:
            if exc_type is None and self.process.is_alive():
                try:
                    self.pipe.send(None)
                except BrokenPipeError:
                    pass
                self.process.join(0.25)
        finally:
            self.pipe.close()
            if self.process.is_alive():
                self.process.terminate()
                self.process.join(0.25)
            if self.process.is_alive():
                self.process.kill()
                self.process.join(1)
            if self.process.is_alive():
                raise SpikeError("worker_cleanup_failed")

    def receive(self, timeout, cancelled=lambda: False):
        deadline = time.monotonic() + timeout
        while True:
            if cancelled():
                raise SpikeError("cancelled")
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise SpikeError("timeout")
            pss = pss_kib(self.process.pid)
            if pss is not None:
                self.peak_pss_kib = max(self.peak_pss_kib or 0, pss)
            if self.pipe.poll(max(0, min(deadline - time.monotonic(), 0.05))):
                if cancelled():
                    raise SpikeError("cancelled")
                if time.monotonic() >= deadline:
                    raise SpikeError("timeout")
                try:
                    status, reply = self.pipe.recv()
                except EOFError:
                    raise SpikeError("worker_exited") from None
                if status != "ok":
                    raise SpikeError(reply)
                return reply

    def request(self, index, timeout=RENDER_TIMEOUT_S, cancelled=lambda: False):
        if cancelled():
            raise SpikeError("cancelled")
        try:
            self.pipe.send(index)
        except BrokenPipeError:
            raise SpikeError("worker_exited") from None
        return self.receive(timeout, cancelled)


def distribution(samples):
    by_rank = sorted(samples)
    return {"p50": round(statistics.median(by_rank), 4),
            "p95": round(by_rank[math.ceil(0.95 * len(by_rank)) - 1], 4)}


def benchmark(model, config, cold, repeats, runtime):
    sessions, warm = [], []
    for run in range(cold):
        start = time.perf_counter()
        with Worker(renderer, model, config, runtime) as worker:
            info = worker.receive(LOAD_TIMEOUT_S)
            info["startup_ms"] = (time.perf_counter() - start) * 1000
            info["first"] = worker.request(0)
            for repeat in range(repeats):
                for step in range(len(PHRASES)):
                    warm.append(worker.request((run + repeat + step) % len(PHRASES)))
            info["sampled_peak_pss_kib"] = worker.peak_pss_kib
        sessions.append(info)
    return {"cold_runs": sessions, "warm": warm, "warm_render_ms": distribution([r["render_ms"] for r in warm]),
            "warm_cpu_ms": distribution([r["cpu_ms"] for r in warm]), "warm_rtf": distribution([r["rtf"] for r in warm])}


def cancel_render(model, config, runtime):
    worker = Worker(renderer, model, config, runtime)
    try:
        with worker:
            worker.receive(LOAD_TIMEOUT_S)
            start = time.monotonic()
            worker.request(10, cancelled=lambda: time.monotonic() - start >= 0.010)
    except SpikeError as error:
        if str(error) != "cancelled":
            raise
        return {"result": "cancelled", "wall_ms_from_submit": (time.monotonic() - start) * 1000,
                "worker_reaped": not worker.process.is_alive()}
    raise SpikeError("finished_before_cancel")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--cold", type=int, choices=range(1, 11), default=3)
    parser.add_argument("--repeats", type=int, choices=range(1, 6), default=2)
    parser.add_argument("--ort-version", choices=ORT_VERSIONS, default=ORT_VERSIONS[0])
    parser.add_argument("--check-cancel", action="store_true")
    args = parser.parse_args()
    if sys.platform != "linux":
        parser.error("Use the Linux host harness")
    os.environ["OPENBLAS_NUM_THREADS"] = "1"
    os.environ["OMP_NUM_THREADS"] = "1"
    runtime = {**VERSIONS, "onnxruntime": args.ort_version}
    try:
        report = benchmark(args.model, args.config, args.cold, args.repeats, runtime)
        if args.check_cancel:
            report["cancellation"] = cancel_render(args.model, args.config, runtime)
    except SpikeError as error:
        print(json.dumps({"result": str(error)}), file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        return 130
    print(json.dumps({"environment": "Linux host", "machine": platform.machine(),
                      "revision": AUDITION_REV, "model_sha256": MODEL_SHA, "config_sha256": CONFIG_SHA,
                      "runtime": runtime, "profile": PROFILE, "sample_rate": RATE, **report}, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
