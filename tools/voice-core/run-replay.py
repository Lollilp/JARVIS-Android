#!/usr/bin/env python3
"""Train only from fixed synthetic voices, then replay sealed trials and report numeric data."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import resource
import subprocess
import tempfile
import wave

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / "voice-core-lab/src/main/java/com/desmond/voicecore/WakeWordEngine.java"
REPLAY = "com.desmond.voicecore.HostReplay"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def candidates(path, label):
    return json.loads((path / "manifest.json").read_text(encoding="utf-8"))["splits"][label]


def materialize(root, row, target, crop=False):
    source = root / row["file"]
    if sha(source) != row["sha256"]:
        raise ValueError("Fixture checksum differs")
    with wave.open(str(source), "rb") as audio:
        if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth(), audio.getnframes()) != (16000, 1, 2, row["samples"]):
            raise ValueError("Expected mono PCM at 16 kHz")
        data = audio.readframes(audio.getnframes())
    if crop:
        start = row["leading_ms"] * 16
        end = row["speech_end_sample"]
        data = data[start * 2:end * 2]
    target.write_bytes(data)
    return target


def replay(command, model, root, rows, scratch):
    pcm = [materialize(root, row, scratch / f"case-{i}.pcm") for i, row in enumerate(rows)]
    inputs = "".join(f"{path}\n" for path in pcm)
    raw = subprocess.check_output(command + ["replay", str(model)], input=inputs, text=True).splitlines()
    results = []
    for row, output in zip(rows, raw, strict=True):
        hits, first, distance, wall, cpu = output.split()
        score = float(distance)
        results.append({"id": row["id"], "expected": row["expected"], "kind": row["kind"], "samples": row["samples"],
                        "hits": int(hits), "first_sample": int(first), "best_distance": score if math.isfinite(score) else None,
                        "wall_seconds": float(wall), "cpu_seconds": float(cpu)})
    return results


def stats(rows):
    values = {}
    for category in sorted({row["kind"] for row in rows}):
        subset = [row for row in rows if row["kind"] == category]
        positives = [row for row in subset if row["expected"] == "local_only"]
        negatives = [row for row in subset if row["expected"] == "none"]
        minutes = sum(row["samples"] / 16000 for row in negatives) / 60
        false_hits = sum(row["hits"] for row in negatives)
        seconds = sum(row["samples"] / 16000 for row in subset)
        values[category] = {"positives": len(positives), "detected": sum(row["hits"] > 0 for row in positives),
                            "negative_trials": len(negatives), "negative_minutes": minutes, "false_hits": false_hits,
                            "negative_trials_with_hits": sum(row["hits"] > 0 for row in negatives),
                            "false_hits_per_hour": false_hits * 60 / minutes if minutes else None,
                            "cpu_seconds": sum(row["cpu_seconds"] for row in subset),
                            "wall_seconds": sum(row["wall_seconds"] for row in subset), "audio_seconds": seconds}
    return values


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("calibrate", "synthetic-holdout", "natural", "p2-holdout", "p2-control"))
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--java", required=True)
    parser.add_argument("--classes", type=Path, required=True)
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--seal", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    command = [args.java, "-cp", str(args.classes), REPLAY]
    args.model.parent.mkdir(parents=True, exist_ok=True)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    code_hash = sha(ENGINE)
    with tempfile.TemporaryDirectory(prefix="core-replay-") as scratch_dir:
        scratch = Path(scratch_dir)
        if args.phase == "calibrate":
            rows = [r for r in candidates(args.corpus, "singleton")
                    if r.get("voice") in {"denis", "dmitri"}]
            positives = [r for r in rows if r["expected"] == "local_only"]
            # Step through fixed speed positions for each voice, leaving four positives per voice untrained.
            templates = [r for r in positives if int(r["id"].rsplit("-", 1)[1]) in (1, 3, 5, 7)]
            file_list = [str(materialize(args.corpus, r, scratch / f"template-{i}.pcm", crop=True))
                         for i, r in enumerate(templates)]
            train = command + ["train", str(args.model)]
            subprocess.check_call(train + ["4"] + file_list)
            scores = replay(command, args.model, args.corpus, rows, scratch)
            nearest_negative = min(r["best_distance"] for r in scores
                                   if r["expected"] == "none" and r["best_distance"] is not None)
            threshold = round(nearest_negative - 0.001, 6)
            subprocess.check_call(train + [str(threshold)] + file_list)
            seal = {"engine_source_sha256": code_hash, "model_sha256": sha(args.model), "threshold": threshold,
                    "template_ids": [r["id"] for r in templates], "pilot_manifest_sha256": sha(args.corpus / "manifest.json")}
            args.seal.write_text(json.dumps(seal, indent=2) + "\n", encoding="utf-8")
        else:
            seal = json.loads(args.seal.read_text(encoding="utf-8"))
            if seal["engine_source_sha256"] != code_hash or seal["model_sha256"] != sha(args.model):
                raise SystemExit("Engine/model changed after calibration")
            if args.phase == "natural":
                rows = candidates(args.corpus, "natural")
            elif args.phase in {"p2-holdout", "p2-control"}:
                rows = candidates(args.corpus, {"p2-holdout": "holdout", "p2-control": "p2-control"}[args.phase])
            else:
                rows = [r for r in candidates(args.corpus, "singleton") if r.get("voice") == "espeak-f3"]
        results = replay(command, args.model, args.corpus, rows, scratch)
    report = {"phase": args.phase, "model": seal, "corpus_manifest_sha256": sha(args.corpus / "manifest.json"),
              "summary": stats(results), "cases": results,
              "process_peak_rss_mib": resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss / 1024}
    args.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"threshold": seal["threshold"], **report["summary"]}))


if __name__ == "__main__":
    main()
