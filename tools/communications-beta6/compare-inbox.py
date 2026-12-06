"""Paired Linux replay on synthetic holdout PCM using the Android gate oracle."""
import argparse
from collections import Counter
from importlib.metadata import version
import json
from pathlib import Path
import subprocess
import sys

import numpy as np
import vosk

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_native_russian as runner


def replay(vad, model, gate, audio, reference_end, pre_roll):
    vad.reset()
    previous_end = fed = 0
    rows = []
    for frame in range(runner.FRAME, len(audio) + 1, runner.FRAME):
        while fed + runner.WINDOW <= frame:
            vad.accept_waveform(audio[fed:fed + runner.WINDOW])
            fed += runner.WINDOW
            while not vad.empty():
                segment = vad.front
                speech = np.asarray(segment.samples)
                start = segment.start
                vad.pop()
                boundary = max(0, start - pre_roll, previous_end)
                previous_end = start + len(speech)
                if len(speech) < runner.RATE // 4:
                    rows.append(("SHORT", frame))
                    continue
                if len(speech) >= runner.LONG_SAMPLES:
                    rows.append(("LONG", frame))
                    continue
                pcm = runner.clip_pcm(np.concatenate((audio[boundary:start], speech)))
                free = runner.decode(model, pcm)
                route = gate.ask("candidate", free) if free else "none"
                if not free:
                    outcome = "FREE_EMPTY"
                elif route == "none":
                    outcome = "NO_RULE" if free.startswith("джарвис ") else "NAME_NOT_FIRST"
                else:
                    grammar = gate.grammar if route == "built-in" else gate.telegram
                    hit = gate.ask("match", free, runner.decode(model, pcm, grammar))
                    outcome = hit if hit != "none" else "RESTRICTED_REJECTED"
                rows.append((outcome, frame))
    matches = [key for key, _ in rows if key in ("inbox", "wake", "other")]
    estimates = [(frame - reference_end) * 1000 / runner.RATE for key, frame in rows if key == "inbox"]
    return matches, Counter(key for key, _ in rows), estimates


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--vad", type=Path, required=True)
    parser.add_argument("--vosk-model", type=Path, required=True)
    args = parser.parse_args()
    if runner.sha(args.vad) != runner.VAD_SHA256 or runner.sherpa_onnx.__version__ != "1.13.4":
        raise ValueError("Use the pinned Silero model and inference dependencies")
    if version("vosk") != "0.3.45":
        raise ValueError("Use the pinned Vosk host dependency")
    manifest = json.loads((args.corpus / "manifest.json").read_text(encoding="utf-8"))
    cases = [
        (row, runner.read_fixture(args.corpus, row))
        for row in manifest["splits"]["holdout"] if row["expected"] in ("inbox", "none")
    ]
    vosk.SetLogLevel(-1)
    model = vosk.Model(str(args.vosk_model))
    with subprocess.Popen(["bash", str(runner.ORACLE)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          encoding="utf-8", bufsize=1) as process:
        gate = runner.GateOracle(process, model)
        try:
            for pause_ms, pre_roll_ms in ((450, 0), (550, 0), (650, 0), (450, 128)):
                vad = runner.vad_model(args.vad, pause_ms)
                scores, stages, boundaries = Counter(), Counter(), []
                for row, audio in cases:
                    hits, steps, estimates = replay(vad, model, gate, audio, row["speech_end_sample"],
                                                     pre_roll_ms * runner.RATE // 1000)
                    if row["expected"] == "none":
                        scores["negative"] += 1
                        scores["false_any"] += bool(hits)
                    else:
                        scores["positive"] += 1
                        scores["inbox_exactly_once"] += hits == ["inbox"]
                        scores["multi_segment"] += steps.total() > 1
                        for step in ["FREE_EMPTY", "NAME_NOT_FIRST", "NO_RULE", "RESTRICTED_REJECTED"]:
                            stages[step] += steps[step]
                        if hits == ["inbox"]:
                            boundaries.extend(estimates)
                print(json.dumps(dict(silence_ms=pause_ms, captured_pre_roll_ms=pre_roll_ms, scores=scores,
                                      positive_segment_stages=stages,
                                      annotated_end_to_emission_estimate_ms=runner.percentiles(boundaries))),
                      flush=True)
        finally:
            process.stdin.close()
    if process.returncode:
        raise RuntimeError(f"Gate oracle exited with code {process.returncode}")


if __name__ == "__main__":
    main()
