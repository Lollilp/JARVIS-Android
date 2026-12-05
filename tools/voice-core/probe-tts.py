#!/usr/bin/env python3
"""Evaluate complete synthetic utterances directly, so VAD is absent from this comparison."""
import argparse
from collections import Counter
import json
from pathlib import Path
import sys

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "voice-recognition"))
import replay as p2

base = p2.base


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", required=True, type=Path)
    parser.add_argument("--vosk", required=True, type=Path)
    parser.add_argument("--zipformer", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--gain-match-dbfs", type=float, help="Match RMS with a peak guard, without retraining")
    args = parser.parse_args()
    plan = json.loads(p2.PLAN.read_text(encoding="utf-8"))
    p2.verify_files(args.vosk, plan["vosk_model"])
    p2.verify_files(args.zipformer, plan["zipformer_model"])
    base.SetLogLevel(-1)
    model = base.Model(str(args.vosk))
    zipformer = p2.zipformer_decoder(args.zipformer)
    splits = json.loads((args.corpus / "manifest.json").read_text(encoding="utf-8"))["splits"]
    report = {}
    for split in ("tuning", "holdout", "p2-control"):
        by_action = {}
        for action, target in {"wake": p2.WAKE, "inbox": p2.INBOX}.items():
            details = {name: Counter(trials=0, nonempty=0, name_token=0, companion_token=0, exact=0)
                       for name in ("vosk", "zipformer")}
            rms = []
            for fixture in splits[split]:
                if fixture["expected"] != action or fixture["kind"] != "ordinary":
                    continue
                signal = base.read_fixture(args.corpus, fixture)
                complete = signal[fixture["leading_ms"] * 16:fixture["speech_end_sample"]]
                energy = max(1e-9, np.sqrt(np.mean(complete ** 2)))
                if args.gain_match_dbfs is not None:
                    factor = min(10 ** (args.gain_match_dbfs / 20) / energy, 0.95 / max(1e-9, np.max(np.abs(complete))))
                    complete = complete * np.float32(factor)
                    energy *= factor
                rms.append(20 * np.log10(energy))
                pcm = base.clip_pcm(complete)
                for name, text in {"vosk": base.decode(model, pcm), "zipformer": zipformer(pcm)}.items():
                    tokens = text.split()
                    details[name].update(trials=1, nonempty=bool(text), name_token=p2.NAME in tokens,
                                         companion_token=("привет" if action == "wake" else "сообщения") in tokens,
                                         exact=text == target)
            by_action[action] = {"median_non_silent_rms_dbfs": float(np.median(rms)), **details}
        report[split] = by_action
    args.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report))


if __name__ == "__main__":
    main()
