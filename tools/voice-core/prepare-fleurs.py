#!/usr/bin/env python3
"""Build a reproducible negative control of licensed natural Russian speech."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tarfile
import wave

REVISION = "5da6429124ce683631bb39124db5b5fd5257b94a"
FLEURS = f"https://huggingface.co/datasets/google/fleurs/tree/{REVISION}/data/ru_ru"
ARH_SHA = "8438527da784a63b427af114b24f9cf57ec27d628dfecd88bc0494476bef2aea"
TSV_SHA = "cd54f261220f49afbb4c128633a737eca4a22f6c0a8233d3cc891478d06676e6"
TARGET = re.compile(r"джарвис|джервис|жарвис|jarvis", re.I)


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write(directory, identifier, clip, sources, category):
    path = directory / f"{identifier}.wav"
    with wave.open(str(path), "wb") as stream:
        stream.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        stream.writeframes(clip)
    return {"id": identifier, "file": path.name, "sha256": sha(path), "samples": len(clip) // 2,
            "expected": "none", "kind": category, "source_ids": sources}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prefix", required=True, type=Path, help="First 64 MiB of the upstream test.tar.gz")
    parser.add_argument("--tsv", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    if sha(args.prefix) != ARH_SHA or sha(args.tsv) != TSV_SHA:
        raise SystemExit("FLEURS upstream content differs from the pinned revision")
    with args.tsv.open(encoding="utf-8") as stream:
        metadata = list(csv.reader(stream, delimiter="\t"))
    eligible = {row[1]: row[0] for row in metadata if not TARGET.search(row[2] + " " + row[3])}
    args.out.mkdir(parents=True, exist_ok=True)
    seen, cases, clips = set(), [], []
    with tarfile.open(args.prefix, "r|gz") as archive:
        for entry in archive:
            name = Path(entry.name).name
            identifier = eligible.get(name)
            if not entry.isfile() or identifier is None or identifier in seen:
                continue
            clip = subprocess.check_output(
                ["ffmpeg", "-v", "error", "-i", "pipe:0", "-ac", "1", "-ar", "16000", "-f", "s16le", "pipe:1"],
                input=archive.extractfile(entry).read(),
            )
            if not 16000 * 2 <= len(clip) <= 16000 * 2 * 35:
                continue
            seen.add(identifier)
            cases.append(write(args.out, f"fleurs-{len(cases)+1:03}", clip, [name], "natural"))
            clips.append((name, clip))
            if len(cases) == 80:
                break
    if len(cases) != 80:
        raise SystemExit("Incomplete deterministic FLEURS selection")
    for offset in range(0, 40, 10):
        group = clips[offset:offset + 10]
        cases.append(write(args.out, f"continuous-{offset//10+1:02}", b"".join(clip for _, clip in group),
                           [name for name, _ in group], "continuous"))
    manifest = {"source": FLEURS, "source_revision": REVISION, "license": "CC BY 4.0",
                "attribution": "Google FLEURS authors and Russian test speakers; mono 16 kHz derivative",
                "test_tsv_rows": len(metadata), "matching_names_in_tsv": len(metadata) - len(eligible),
                "splits": {"natural": cases}}
    (args.out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(len(cases), sum(case["samples"] for case in cases if case["kind"] == "natural") / 16000)


if __name__ == "__main__":
    main()
