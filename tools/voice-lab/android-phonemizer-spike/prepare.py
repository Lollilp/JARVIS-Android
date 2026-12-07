#!/usr/bin/env python3
"""Build local test inputs from the pinned Piper wheel. Never downloads assets."""
import argparse
import hashlib
import json
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ort-arm64-spike"))
from fixtures import CHALLENGES, PHRASES, collect, emit_header

HEADER_SHA = "04be2e17c4ed67e72c18c075bde8eba20afd44d26994d656800035c4cd358700"


def array(values):
    return "{" + ", ".join(map(str, values)) + "}"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("config", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    from piper.voice import ESPEAK_DATA_DIR

    vectors, summary = collect(args.config)
    header = emit_header(vectors).encode()
    if hashlib.sha256(header).hexdigest() != HEADER_SHA:
        raise ValueError("prior reference changed")
    config = json.loads(args.config.read_text(encoding="utf-8"))
    table = config["phoneme_id_map"]
    args.out.mkdir(parents=True, exist_ok=False)
    (args.out / "fixtures.inc").write_bytes(header)
    (args.out / "Corpus.java").write_text(
        "package io.jarvis.c63phonemizer;\nfinal class Corpus {\n"
        f"    static final String DATA_SHA = {json.dumps(summary['espeak_data_sha256'])};\n"
        "    static final String[] PHRASES = " + array(map(json.dumps, PHRASES + CHALLENGES)) + ";\n"
        "    static final String[] SYMBOLS = " + array(map(json.dumps, table)) + ";\n"
        "    static final String[] CLUSTERS = " + array(json.dumps("".join(p)) for p in config["vowel_clusters"]) + ";\n"
        "    static final int[][] VALUES = " + array(map(array, table.values())) + ";\n"
        "    static final int[][][] IDS = " + array(array(map(array, case)) for case in vectors) + ";\n}\n",
        encoding="utf-8")
    shutil.copytree(ESPEAK_DATA_DIR, args.out / "assets" / "espeak-ng-data")
    print(json.dumps({**summary, "reference_sha256": HEADER_SHA}))


if __name__ == "__main__":
    main()
