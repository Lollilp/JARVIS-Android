#!/usr/bin/env python3
"""Compare one Silero profile with real host Vosk on synthetic Russian PCM."""
import argparse
import base64
from collections import Counter
import hashlib
from importlib.metadata import version
import json
from pathlib import Path
import resource
import subprocess
import time
import wave

import numpy as np
import sherpa_onnx
from vosk import KaldiRecognizer, Model, SetLogLevel

RATE, FRAME, WINDOW = 16000, 1280, 512
LONG_SAMPLES = RATE * 79 // 10
VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
ORACLE = Path(__file__).parent / "voice-stability/run_gate_oracle.sh"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


class GateOracle:
    def __init__(self, process, model):
        self.process = process
        self.grammar = json.loads(self.receive())
        phrases = self.receive().split("|")
        words = sorted({word for phrase in phrases for word in phrase.split()
                        if model.vosk_model_find_word(word) > 0})
        known = set(words)
        self.telegram = self.grammar + [phrase for phrase in phrases
                                       if all(word in known for word in phrase.split())]
        process.stdin.write("|".join(words) + "\n")
        process.stdin.flush()

    def receive(self):
        line = self.process.stdout.readline()
        if not line:
            raise RuntimeError("Java rules process ended unexpectedly")
        return line.rstrip("\n")

    def ask(self, action, *values):
        fields = [action] + [base64.b64encode(v.encode("utf-8")).decode("ascii") for v in values]
        self.process.stdin.write("\t".join(fields) + "\n")
        self.process.stdin.flush()
        return self.receive()


def clip_pcm(segment):
    # Match the app's 250 ms leading and 750 ms trailing PCM padding and sample conversion.
    pcm = np.zeros(len(segment) + RATE, dtype="<i2")
    pcm[RATE//4:RATE//4+len(segment)] = np.clip(np.floor(segment * 32768 + 0.5),
                                               -32768, 32767).astype("<i2")
    return pcm


def decode(model, pcm, grammar=None):
    recognizer = (KaldiRecognizer(model, RATE) if grammar is None
                  else KaldiRecognizer(model, RATE, json.dumps(grammar, ensure_ascii=False)))
    results = []
    for start in range(0, len(pcm), 4000):
        if recognizer.AcceptWaveform(pcm[start:start + 4000].tobytes()):
            results.append(json.loads(recognizer.Result()).get("text", "").strip())
    results.append(json.loads(recognizer.FinalResult()).get("text", "").strip())
    return " ".join(result for result in results if result)


def vad_model(path, pause_ms):
    config = sherpa_onnx.VadModelConfig()
    config.silero_vad.model = str(path)
    config.silero_vad.threshold = 0.5
    config.silero_vad.min_speech_duration = 0.25
    config.silero_vad.min_silence_duration = pause_ms / 1000
    config.silero_vad.max_speech_duration = 8
    config.silero_vad.window_size = WINDOW
    config.sample_rate = RATE
    config.num_threads = 1
    return sherpa_onnx.VoiceActivityDetector(config, buffer_size_in_seconds=60)


def read_fixture(root, case):
    path = root / case["file"]
    if sha(path) != case["sha256"]:
        raise ValueError(f"Fixture checksum mismatch: {case['id']}")
    with wave.open(str(path), "rb") as file:
        if (file.getnchannels(), file.getsampwidth(), file.getframerate(),
                file.getnframes()) != (1, 2, RATE, case["samples"]):
            raise ValueError(f"Fixture format mismatch: {case['id']}")
        return np.frombuffer(file.readframes(file.getnframes()), dtype="<i2").astype(np.float32) / 32768


def replay(vad, model, gate, samples, speech_end, quarantine_long):
    vad.reset()
    epochs = []
    seen = None
    quarantined = False
    fed = 0
    vad_ns = 0
    # Virtual microphone supplies 80 ms frames. Decoder is called inline, so host wall time
    # never alters sample positions or simulates the Android ASR queue.
    for frame_end in range(FRAME, len(samples) + 1, FRAME):
        while fed + WINDOW <= frame_end:
            start = time.perf_counter_ns()
            vad.accept_waveform(samples[fed:fed + WINDOW])
            vad_ns += time.perf_counter_ns() - start
            fed += WINDOW
            if quarantine_long and vad.is_speech_detected():
                if seen is None:
                    seen = fed
                quarantined |= fed - seen >= LONG_SAMPLES
            while not vad.empty():
                segment = vad.front
                signal = np.asarray(segment.samples, dtype=np.float32)
                vad.pop()
                count = len(signal)
                position = segment.start
                row = dict(duration_ms=count * 1000 / RATE,
                           emitted_after_edge_est_ms=(fed - position - count) * 1000 / RATE,
                           emitted_after_annotated_end_ms=(frame_end - speech_end) * 1000 / RATE)
                epochs.append(row)
                if quarantined:
                    row["outcome"] = "quarantined"
                    continue
                if count >= LONG_SAMPLES or count < RATE // 4:
                    row["outcome"] = "long" if count >= LONG_SAMPLES else "short"
                    continue
                pcm = clip_pcm(signal)
                start = time.perf_counter_ns()
                free = decode(model, pcm)
                row["free_decode_wall_ms"] = (time.perf_counter_ns() - start) / 1e6
                if not free:
                    row["outcome"] = "free_empty"
                    continue
                candidate = gate.ask("candidate", free)
                if candidate == "none":
                    row["outcome"] = "no_candidate"
                    continue
                start = time.perf_counter_ns()
                restricted = decode(model, pcm, gate.grammar if candidate == "built-in" else gate.telegram)
                row["restricted_decode_wall_ms"] = (time.perf_counter_ns() - start) / 1e6
                hit = gate.ask("match", free, restricted)
                row["outcome"] = ("restricted_empty" if not restricted else "rejected") if hit == "none" else hit
            if quarantine_long and not vad.is_speech_detected():
                seen = None
                quarantined = False
    return epochs, vad_ns


def percentiles(values):
    if not values:
        return None
    return {f"p{p}": round(float(np.percentile(values, p)), 3) for p in (50, 95)}


def summarize(cases, cpu, wall, rss):
    segments = [seg for case in cases for seg in case["segments"]]
    outcomes = Counter(s["outcome"] for s in segments)
    decoded = [s for s in segments if "free_decode_wall_ms" in s]
    negative = [c for c in cases if c["expected"] == "none"]
    false_positives = Counter(a for c in negative for a in c["actions"])
    positive = [c for c in cases if c["expected"] != "none"]
    successful = Counter(c["expected"] for c in positive if c["actions"] == [c["expected"]])
    annotated_ends = [s["emitted_after_annotated_end_ms"] for c in positive
                     if c["actions"] == [c["expected"]] for s in c["segments"]
                     if s["outcome"] == c["expected"]]
    return dict(
        positives=dict(Counter(c["expected"] for c in positive)), successes=dict(successful),
        false_positive_actions=dict(false_positives), negative_cases=len(negative),
        negative_pcm_seconds=round(sum(c["samples"] for c in negative)/RATE, 3),
        segments=len(segments), segment_outcomes=dict(outcomes), decoded=len(decoded),
        free_empty_rate=outcomes["free_empty"]/len(decoded) if decoded else None,
        no_segment_positive=sum(not c["segments"] for c in positive),
        multi_segment_positive=sum(len(c["segments"]) > 1 for c in positive),
        longest_segment_ms=max((s["duration_ms"] for s in segments), default=0),
        free_decode_wall_ms=percentiles([s["free_decode_wall_ms"] for s in decoded]),
        restricted_decode_wall_ms=percentiles([s["restricted_decode_wall_ms"] for s in segments
                                              if "restricted_decode_wall_ms" in s]),
        vad_wall_ms_per_case=percentiles([c["vad_compute_wall_ms"] for c in cases]),
        vad_edge_to_emission_est_ms=percentiles([s["emitted_after_edge_est_ms"] for s in segments]),
        annotated_end_to_emission_est_ms=percentiles(annotated_ends),
        python_process_cpu_seconds=round(cpu, 3), replay_wall_seconds=round(wall, 3),
        python_process_peak_rss_mib=round(rss/1024, 2),
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--vad", type=Path, required=True)
    parser.add_argument("--vosk-model", type=Path, required=True)
    parser.add_argument("--profile", type=int, choices=(450, 550, 650), required=True)
    parser.add_argument("--split", choices=("tuning", "holdout"), required=True)
    parser.add_argument("--quarantine-long", action="store_true", help="Test-only discard until silence")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    if sha(args.vad) != VAD_SHA256:
        raise ValueError("Mismatched Silero model")
    if sherpa_onnx.__version__ != "1.13.4" or version("vosk") != "0.3.45":
        raise ValueError("Use the pinned host test dependencies")
    spec = json.loads((args.corpus / "manifest.json").read_text(encoding="utf-8"))
    SetLogLevel(-1)
    vad = vad_model(args.vad, args.profile)
    model = Model(str(args.vosk_model))
    with subprocess.Popen(["bash", str(ORACLE)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          encoding="utf-8", bufsize=1) as process:
        try:
            gate = GateOracle(process, model)
            cases = []
            cpu, wall = time.process_time(), time.perf_counter()
            for fixture in spec["splits"][args.split]:
                audio = read_fixture(args.corpus, fixture)
                segments, vad_ns = replay(vad, model, gate, audio, fixture["speech_end_sample"],
                                          args.quarantine_long)
                actions = [s["outcome"] for s in segments if s["outcome"] in ("wake", "inbox", "other")]
                cases.append(dict(id=fixture["id"], expected=fixture["expected"], kind=fixture["kind"],
                                  samples=fixture["samples"], vad_compute_wall_ms=vad_ns / 1e6,
                                  segments=segments, actions=actions))
            summary = summarize(cases, time.process_time() - cpu, time.perf_counter() - wall,
                                resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)
        finally:
            process.stdin.close()
    if process.returncode:
        raise RuntimeError(f"Gate oracle exited with code {process.returncode}")
    output = dict(profile_ms=args.profile, split=args.split, quarantine_long=args.quarantine_long,
                  base_commit=spec["base_commit"], corpus_sha256=sha(args.corpus / "manifest.json"),
                  model_acoustic_sha256=sha(args.vosk_model / "am/final.mdl"),
                  vocabulary_sha256=sha(args.vosk_model / "graph/HCLr.fst"),
                  environment="Linux host PCM, serial ASR, inbox route model; no Android dispatch",
                  sherpa_onnx=sherpa_onnx.__version__, vosk=version("vosk"), summary=summary, cases=cases)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(output, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary))


if __name__ == "__main__":
    main()
