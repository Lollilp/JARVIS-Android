#!/usr/bin/env python3
"""Compare downstream ASR only inside sealed wake windows, using P2's unchanged host rules."""
import argparse
from collections import Counter
import json
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/voice-recognition"))
import replay as p2

base = p2.base
PRE = 12800
POST = 25600
TARGETS = {p2.WAKE: "wake", p2.INBOX: "inbox"}


def result_for(text, model, pcm, gate):
    if not text:
        return "empty"
    route = gate.ask("candidate", text)
    if route == "none":
        return "none"
    grammar = gate.grammar if route == "built-in" else gate.telegram
    return gate.ask("match", text, base.decode(model, pcm, grammar))


def score_rows(rows):
    positives = Counter(row["expected"] for row in rows if row["expected"] != "none")
    emitted = Counter(row["expected"] for row in rows if row["wake_candidate"] and row["expected"] != "none")
    covered = Counter(row["expected"] for row in rows if row["complete_annotation"] and row["expected"] != "none")
    return {
        "positives": dict(positives), "wake_candidates": dict(emitted), "complete_annotated_windows": dict(covered),
        "negative_cases": sum(row["expected"] == "none" for row in rows),
        "negative_wake_candidates": sum(row["expected"] == "none" and row["wake_candidate"] for row in rows),
        "baseline_exact": dict(Counter(row["expected"] for row in rows if row["expected"] != "none" and row["baseline"] == [row["expected"]])),
        "backends": {name: {
            "raw_exact": dict(Counter(row["expected"] for row in rows
                                      if row["expected"] != "none" and row.get(name, {}).get("raw") == row["expected"])),
            "gate_exact": dict(Counter(row["expected"] for row in rows
                                       if row["expected"] != "none" and row.get(name, {}).get("gate") == row["expected"])),
            "wrong_or_negative_actions": sum(row.get(name, {}).get("gate") in {"wake", "inbox", "other"}
                                             and row[name]["gate"] != row["expected"] for row in rows),
            "decision_ms": base.percentiles([row[name]["ms"] for row in rows if name in row]),
        } for name in ("vosk", "zipformer")},
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", required=True, type=Path)
    parser.add_argument("--split", choices=("holdout", "p2-control"), required=True)
    parser.add_argument("--hits", required=True, type=Path)
    parser.add_argument("--vosk", required=True, type=Path)
    parser.add_argument("--zipformer", required=True, type=Path)
    parser.add_argument("--silero", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--inject-trigger", action="store_true", help="Test the handoff with a synthetic timing marker")
    args = parser.parse_args()
    plan = json.loads(p2.PLAN.read_text(encoding="utf-8"))
    p2.verify_files(args.vosk, plan["vosk_model"])
    p2.verify_files(args.zipformer, plan["zipformer_model"])
    if base.sha(args.silero) != base.VAD_SHA256:
        raise SystemExit("Pinned Silero model required")
    probe = json.loads(args.hits.read_text(encoding="utf-8"))
    manifest_file = args.corpus / "manifest.json"
    if probe["phase"] != "p2-" + args.split.removeprefix("p2-") or probe["corpus_manifest_sha256"] != base.sha(manifest_file):
        raise SystemExit("Wake results and PCM manifest differ")
    cases = json.loads(manifest_file.read_text(encoding="utf-8"))["splits"][args.split]
    hits = {row["id"]: row["first_sample"] for row in probe["cases"]}
    if set(hits) != {case["id"] for case in cases}:
        raise SystemExit("Wake results and PCM cases differ")
    base.SetLogLevel(-1)
    model = base.Model(str(args.vosk))
    zipformer = p2.zipformer_decoder(args.zipformer)
    vad = base.vad_model(args.silero, 450)
    rows = []
    with subprocess.Popen(["bash", str(base.ORACLE)], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, encoding="utf-8") as process:
        try:
            gate = base.GateOracle(process, model)
            for case in cases:
                audio = base.read_fixture(args.corpus, case)
                annotation = case["speech_end_sample"]
                segments, _ = base.replay(vad, model, gate, audio, annotation, False)
                baseline = [seg["outcome"] for seg in segments if seg["outcome"] in {"wake", "inbox", "other"}]
                hit = hits[case["id"]]
                if args.inject_trigger:
                    # Synthetic intervention: greeting ends in the name, Inbox starts with it.
                    hit = annotation if case["expected"] == "wake" else (case["leading_ms"] + 650) * 16
                row = {"id": case["id"], "expected": case["expected"], "baseline": baseline,
                       "wake_candidate": hit > 0, "complete_annotation": False}
                if hit > 0:
                    left, right = max(0, hit - PRE), min(len(audio), hit + POST)
                    row["complete_annotation"] = left <= case["leading_ms"] * 16 and right >= annotation
                    pcm = base.clip_pcm(audio[left:right])
                    for label in ("vosk", "zipformer"):
                        start = time.perf_counter_ns()
                        text = base.decode(model, pcm) if label == "vosk" else zipformer(pcm)
                        decision = result_for(text, model, pcm, gate)
                        row[label] = {"raw": TARGETS.get(text, "none"), "gate": decision,
                                      "ms": (time.perf_counter_ns() - start) / 1e6}
                rows.append(row)
        finally:
            process.stdin.close()
    if process.returncode:
        raise RuntimeError("The production-rule oracle stopped unexpectedly")
    report = {"split": args.split, "injected": args.inject_trigger, "model_sha256": probe["model"]["model_sha256"],
              "summary": score_rows(rows), "cases": rows}
    args.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report["summary"]))


if __name__ == "__main__":
    main()
