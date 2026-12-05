#!/usr/bin/env python3
"""Measure a phoneme approximation on the bundled Chinese/English streaming KWS."""
import argparse
import json
from pathlib import Path
import resource
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_native_kws as kws
import test_native_russian as base

KEYWORD = "JH AA1 R V IH0 S :1.5 #0.4 @JARVIS_LOCAL"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cases = json.loads((args.corpus / "manifest.json").read_text(encoding="utf-8"))["splits"]["singleton"]
    tokens = {line.split()[0] for line in (kws.ASSETS / "tokens.txt").read_text().splitlines()}
    if not set(KEYWORD.split()[:6]) <= tokens:
        raise ValueError("The phoneme probe no longer matches the packaged model")
    spotter = kws.make_spotter(kws.ASSETS / "empty_keywords.txt")
    rows = []
    wall, cpu = time.perf_counter(), time.process_time()
    for case in cases:
        samples = base.read_fixture(args.corpus, case)
        stream = spotter.create_stream(KEYWORD)
        hits = []
        # The generated cases already include at least 1.6 s of trailing PCM.
        for start in range(0, len(samples), base.FRAME):
            end = min(start + base.FRAME, len(samples))
            stream.accept_waveform(base.RATE, samples[start:end])
            while spotter.is_ready(stream):
                spotter.decode_stream(stream)
                if spotter.get_result(stream) == "JARVIS_LOCAL":
                    hits.append(end)
                    spotter.reset_stream(stream)
        rows.append({"id": case["id"], "expected": case["expected"], "hits": len(hits),
                     "estimated_end_to_hit_ms": (hits[0] - case["speech_end_sample"]) * 1000 / base.RATE
                                              if hits and case["expected"] == "local_only" else None})
    usage = {"wall_seconds": time.perf_counter() - wall, "cpu_seconds": time.process_time() - cpu,
             "python_peak_rss_mib": resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024}
    stats = {
        "positive_trials": sum(case["expected"] == "local_only" for case in rows),
        "positive_single_hit": sum(case["expected"] == "local_only" and case["hits"] == 1 for case in rows),
        "negative_trials": sum(case["expected"] == "none" for case in rows),
        "negative_trials_with_hits": sum(case["expected"] == "none" and case["hits"] > 0 for case in rows),
    }
    result = {"keyword": KEYWORD, "corpus_sha256": base.sha(args.corpus / "manifest.json"),
              "model_hashes": {p.name: base.sha(p) for p in sorted(kws.ASSETS.glob("*.onnx"))},
              "usage": usage, "summary": stats, "cases": rows}
    args.out.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({**stats, **usage}))


if __name__ == "__main__":
    main()
