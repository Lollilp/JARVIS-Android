#!/usr/bin/env python3
"""Offline P2 experiments on generated fixtures. Reports contain classifications and timings only."""
import argparse
from collections import Counter
from contextlib import ExitStack, contextmanager
import hashlib
from importlib.metadata import version
import json
from pathlib import Path
import re
import resource
import struct
import subprocess
import sys
import time

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import test_native_russian as base

PLAN = HERE / "candidates.json"
WAKE, NAME = "привет джарвис", "джарвис"
INBOX = "джарвис сообщения"
OUTPUTS = {"wake", "inbox", "other", "local_only"}
FROZEN_CONTROL = "f4f6300707f8ec8760042262fdfe4bd338e3a8794e0dadeb7a4b0a8dd0d42bd2"


def normalize_asr(text):
    # Strip only punctuation expected in final Russian text. Preserve each token and its order.
    phrase = text.strip().lower()
    if not re.fullmatch(r"[а-яё]+(?:[ ,]+[а-яё]+)*[.!?…]?", phrase):
        return ""
    return " ".join(phrase.rstrip(".!?…").replace(",", " ").split())


def can_try_local_greeting(free):
    words = free.split()
    return (2 <= len(words) <= 4 and words[0] == "привет"
            and all(re.fullmatch(r"[а-яё]+", word) for word in words)
            and not set(words[1:]) & {"не", "нет", "без", "отмена"})


def local_greeting(model, pcm, grammar):
    rec = base.KaldiRecognizer(model, base.RATE, json.dumps(grammar, ensure_ascii=False))
    rec.SetWords(True)
    results = []
    for offset in range(0, len(pcm), 4000):
        if rec.AcceptWaveform(pcm[offset:offset + 4000].tobytes()):
            results.extend(json.loads(rec.Result()).get("result", []))
    results.extend(json.loads(rec.FinalResult()).get("result", []))
    return ([token["word"] for token in results] == ["привет", NAME]
            and all(token["conf"] >= 0.85 for token in results))


def boundary_pcm(audio, signal, start, fed, previous_end, pre_ms, post_ms):
    end = start + len(signal)
    if not 0 <= start <= end <= fed <= len(audio):
        raise ValueError("VAD supplied a boundary outside the fed samples")
    left = min(start, max(previous_end, start - pre_ms * base.RATE // 1000, 0))
    right = min(fed, end + post_ms * base.RATE // 1000)
    return np.concatenate((audio[left:start], signal, audio[end:right])), left, right


def detected_segments(vad, audio):
    vad.reset()
    fed = 0
    for frame_end in range(base.FRAME, len(audio) + 1, base.FRAME):
        while fed + base.WINDOW <= frame_end:
            vad.accept_waveform(audio[fed:fed + base.WINDOW])
            fed += base.WINDOW
            while not vad.empty():
                segment = vad.front
                signal = np.array(segment.samples, dtype=np.float32, copy=True)
                vad.pop()
                yield signal, segment.start, fed, frame_end


def command_result(free, model, pcm, gate, config):
    if free == NAME and config.get("single_local"):
        restricted = base.decode(model, pcm, gate.grammar)
        return "local_only" if restricted == NAME else "rejected"
    if config.get("single_local"):
        return "no_candidate" if free else "free_empty"
    if not free:
        return "free_empty"
    route = gate.ask("candidate", free)
    if route == "none":
        if config.get("local_prefix_rescue") and can_try_local_greeting(free):
            if local_greeting(model, pcm, gate.grammar):
                return "wake"
        return "no_candidate"
    grammar = gate.grammar if route == "built-in" else gate.telegram
    restricted = base.decode(model, pcm, grammar)
    result = gate.ask("match", free, restricted)
    return ("restricted_empty" if not restricted else "rejected") if result == "none" else result


def zipformer_decoder(directory):
    model = base.sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=str(directory / "encoder.int8.onnx"), decoder=str(directory / "decoder.onnx"),
        joiner=str(directory / "joiner.int8.onnx"), tokens=str(directory / "tokens.txt"),
        num_threads=1, sample_rate=base.RATE, feature_dim=80, decoding_method="greedy_search",
    )

    def recognize(pcm):
        stream = model.create_stream()
        stream.accept_waveform(base.RATE, pcm.astype(np.float32) / 32768)
        model.decode_stream(stream)
        return normalize_asr(stream.result.text)

    return recognize


@contextmanager
def whisper_decoder(binary, model):
    with subprocess.Popen([str(binary), str(model)], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as process:
        try:
            if process.stdout.readline() != b"READY\n":
                raise RuntimeError("whisper.cpp worker could not load its model")

            def recognize(pcm):
                samples = (pcm.astype("<f4") / 32768).astype("<f4", copy=False)
                process.stdin.write(struct.pack("<I", len(samples)) + samples.tobytes())
                process.stdin.flush()
                line = process.stdout.readline()
                if not line:
                    raise RuntimeError("whisper.cpp worker stopped during inference")
                return normalize_asr(line.decode("utf-8"))

            yield recognize
        finally:
            process.stdin.close()
    if process.returncode:
        raise RuntimeError(f"whisper.cpp worker exited with code {process.returncode}")


def verify_files(directory, expected):
    for name, digest in expected.items():
        if base.sha(directory / name) != digest:
            raise ValueError(f"Unexpected model component: {name}")


def inventory(cases):
    files = "".join(f"{case['sha256']}  {case['file']}\n" for case in cases)
    return hashlib.sha256(files.encode("utf-8")).hexdigest()


def run_case(path, fixture, vad, recognize, model, gate, config):
    audio = base.read_fixture(path, fixture)
    expected = fixture["expected"]
    pos = fixture["leading_ms"] * base.RATE // 1000
    previous_end = 0
    rows, actions = [], []
    native = list(detected_segments(vad, audio))
    for i, (signal, start, fed, frame_end) in enumerate(native):
        row = {"duration_ms": len(signal) * 1000 / base.RATE}
        rows.append(row)
        count = len(signal)
        if count >= base.LONG_SAMPLES or count < base.RATE // 4:
            row["outcome"] = "long" if count >= base.LONG_SAMPLES else "short"
            previous_end = start + count
            continue
        bounded, left, right = boundary_pcm(audio, signal, start, fed, previous_end,
                                            config["pre_ms"], config["post_ms"])
        previous_end = start + count
        if len(bounded) >= base.LONG_SAMPLES:
            row["outcome"] = "long"
            continue
        # Annotations below are evaluation only. No label or expected time reaches a decoder.
        row["pre_added_ms"] = (start - left) * 1000 / base.RATE
        row["tail_added_ms"] = (right - previous_end) * 1000 / base.RATE
        if i == 0 and expected != "none":
            row["onset_late_vad_ms"] = max(0, start - pos) * 1000 / base.RATE
            row["onset_late_input_ms"] = max(0, left - pos) * 1000 / base.RATE
        pcm = base.clip_pcm(bounded)
        begin = time.perf_counter_ns()
        free = recognize(pcm)
        row["free_decode_wall_ms"] = (time.perf_counter_ns() - begin) / 1e6
        row["raw_class"] = {WAKE: "wake", INBOX: "inbox", NAME: "local_only"}.get(free, "other")
        outcome = command_result(free, model, pcm, gate, config)
        row["decision_wall_ms"] = (time.perf_counter_ns() - begin) / 1e6
        row["estimated_end_to_emission_ms"] = (frame_end - fixture["speech_end_sample"]) * 1000 / base.RATE
        row["outcome"] = outcome
        if outcome in OUTPUTS:
            actions.append(outcome)
    return {"id": fixture["id"], "kind": fixture["kind"], "expected": expected,
            "samples": len(audio), "segments": rows, "actions": actions}


def summary(cases):
    positives, success, failures, raw, by_kind = Counter(), Counter(), Counter(), Counter(), Counter()
    segments = []
    accepted_delays = []
    negatives = [c for c in cases if c["expected"] == "none"]
    for case in cases:
        segments.extend(case["segments"])
        expected = case["expected"]
        if expected == "none":
            continue
        positives[expected] += 1
        if any(s.get("raw_class") == expected for s in case["segments"]):
            raw[expected] += 1
        if case["actions"] == [expected]:
            success[expected] += 1
            by_kind[f"{expected}/{case['kind']}"] += 1
            accepted_delays.extend(s["estimated_end_to_emission_ms"] for s in case["segments"]
                                   if s["outcome"] == expected)
        else:
            failures.update(case["actions"])
    return {
        "positives": dict(positives), "successes": dict(success), "raw_exact": dict(raw),
        "successes_by_kind": dict(by_kind), "wrong_positive_actions": dict(failures),
        "negative_cases": len(negatives),
        "negative_pcm_seconds": sum(c["samples"] for c in negatives) / base.RATE,
        "negative_cases_with_hits": sum(bool(c["actions"]) for c in negatives),
        "false_actions": dict(Counter(hit for case in negatives for hit in case["actions"])),
        "outcomes": dict(Counter(s["outcome"] for s in segments)),
        "split_positive_trials": sum(c["expected"] != "none" and len(c["segments"]) > 1 for c in cases),
        "free_decode_wall_ms": base.percentiles([s["free_decode_wall_ms"] for s in segments if "free_decode_wall_ms" in s]),
        "decision_wall_ms": base.percentiles([s["decision_wall_ms"] for s in segments if "decision_wall_ms" in s]),
        "end_to_emission_estimate_ms": base.percentiles(accepted_delays),
        "vad_start_after_annotation_ms": base.percentiles([s["onset_late_vad_ms"] for s in segments if "onset_late_vad_ms" in s]),
        "input_start_after_annotation_ms": base.percentiles([s["onset_late_input_ms"] for s in segments if "onset_late_input_ms" in s]),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--split", required=True, choices=("tuning", "holdout", "p2-control", "singleton"))
    parser.add_argument("--candidate", required=True)
    parser.add_argument("--vad", type=Path, required=True)
    parser.add_argument("--vosk-model", type=Path, required=True)
    parser.add_argument("--zipformer-dir", type=Path)
    parser.add_argument("--whisper-bin", type=Path)
    parser.add_argument("--whisper-model", type=Path)
    parser.add_argument("--frozen-from", type=Path, help="Required completed tuning report for p2-control")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    plan = json.loads(PLAN.read_text(encoding="utf-8"))
    config = plan["candidates"][args.candidate]
    if bool(config.get("single_local")) != (args.split == "singleton"):
        parser.error("Single-word candidates are restricted to the singleton corpus")
    if base.sha(args.vad) != base.VAD_SHA256:
        raise ValueError("Mismatched Silero model")
    versions = {"sherpa": base.sherpa_onnx.__version__, "vosk": version("vosk")}
    if versions != {"sherpa": "1.13.4", "vosk": "0.3.45"}:
        raise ValueError("Use the pinned host dependencies")
    verify_files(args.vosk_model, plan["vosk_model"])
    provenance = {"plan": base.sha(PLAN), "code": base.sha(Path(__file__)), "helper": base.sha(HERE.parent / "test_native_russian.py"),
                  "oracle": base.sha(HERE.parent / "voice-stability/RussianGateOracle.java"),
                  "candidate": args.candidate, "config": config, "versions": versions,
                  "vosk_inventory": {str(p.relative_to(args.vosk_model)): base.sha(p)
                                     for p in sorted(args.vosk_model.rglob("*")) if p.is_file()},
                  "vad": base.VAD_SHA256}
    if config["backend"] == "zipformer":
        verify_files(args.zipformer_dir, plan["zipformer_model"])
        provenance["zipformer"] = plan["zipformer_model"]
    if config["backend"] == "whisper":
        if base.sha(args.whisper_model) != plan["whisper_model_sha256"]:
            raise ValueError("Unexpected Whisper model")
        provenance["whisper"] = {"model": plan["whisper_model_sha256"], "worker": base.sha(args.whisper_bin),
                                  "source": base.sha(HERE / "whisper-replay.cpp")}

    fingerprint = hashlib.sha256(json.dumps(provenance, sort_keys=True).encode()).hexdigest()
    manifest = json.loads((args.corpus / "manifest.json").read_text(encoding="utf-8"))
    if args.split == "p2-control":
        if args.frozen_from is None:
            parser.error("--frozen-from <tuning-report.json> is required before independent control")
        pilot = json.loads(args.frozen_from.read_text(encoding="utf-8"))
        if pilot.get("split") != "tuning" or pilot.get("fingerprint") != fingerprint or not pilot.get("summary"):
            raise ValueError("Independent control configuration differs from the completed tuning run")
        if inventory(manifest["splits"][args.split]) != FROZEN_CONTROL:
            raise ValueError("Independent corpus inventory has changed")

    base.SetLogLevel(-1)
    vad = base.vad_model(args.vad, config["pause_ms"])
    model = base.Model(str(args.vosk_model))
    whole_begin = time.perf_counter()
    with ExitStack() as stack:
        process = stack.enter_context(subprocess.Popen(
            ["bash", str(base.ORACLE)], stdin=subprocess.PIPE, stdout=subprocess.PIPE, encoding="utf-8"))
        stack.callback(process.stdin.close)
        gate = base.GateOracle(process, model)
        backend = config["backend"]
        if backend == "vosk":
            def recognize(pcm):
                return base.decode(model, pcm)
        elif backend == "zipformer":
            recognize = zipformer_decoder(args.zipformer_dir)
        else:
            recognize = stack.enter_context(whisper_decoder(args.whisper_bin, args.whisper_model))
        cpu, wall = time.process_time(), time.perf_counter()
        rows = [run_case(args.corpus, fixture, vad, recognize, model, gate, config)
                for fixture in manifest["splits"][args.split]]
        usage = {"replay_wall_seconds": time.perf_counter() - wall, "python_cpu_seconds": time.process_time() - cpu}
    if process.returncode:
        raise RuntimeError(f"Gate oracle exited with code {process.returncode}")
    child = resource.getrusage(resource.RUSAGE_CHILDREN)
    usage.update(whole_wall_seconds=time.perf_counter() - whole_begin,
                 child_cpu_seconds=child.ru_utime + child.ru_stime, max_child_rss_mib=child.ru_maxrss / 1024,
                 python_peak_rss_mib=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024)
    result = {"split": args.split, "fingerprint": fingerprint, "provenance": provenance,
              "corpus_inventory": inventory(manifest["splits"][args.split]), "usage": usage,
              "summary": summary(rows), "cases": rows}
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"candidate": args.candidate, **result["summary"], **usage}))


if __name__ == "__main__":
    main()
