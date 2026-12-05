#!/usr/bin/env python3
"""Prepare model-only assets for the isolated microphone lab."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

PINNED = {
    "am/final.mdl": "36d67b53dc90d96ea48097f9e17e7c5937689ad76cb8bed25091317bbaf25919",
    "graph/HCLr.fst": "0b096f4676f306aa3e60d2244ef1e24c5c699b8794acf3c3946b59bcc9dca831",
}


def sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ("vosk", "silero", "model", "seal", "grammar", "out"):
        parser.add_argument(f"--{flag}", required=True, type=Path)
    args = parser.parse_args()
    for name, fingerprint in PINNED.items():
        if sha(args.vosk / name) != fingerprint:
            raise SystemExit("Vosk model differs from Beta 5.0.5")
    if sha(args.silero) != "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6":
        raise SystemExit("Silero asset differs from Beta 5.0.5")
    if sha(args.model) != json.loads(args.seal.read_text())["model_sha256"]:
        raise SystemExit("KWS model was modified after calibration")
    grammar = json.loads(args.grammar.read_text())
    if not isinstance(grammar, list) or not {"привет джарвис", "[unk]"} <= set(grammar):
        raise SystemExit("Missing built-in Beta 5.0.5 greeting grammar")
    args.out.mkdir(parents=True, exist_ok=True)
    shutil.copytree(args.vosk, args.out / "ru-vosk")
    shutil.copyfile(args.silero, args.out / "silero_vad.onnx")
    shutil.copyfile(args.model, args.out / "jarvis-templates.bin")
    (args.out / "greeting-grammar.json").write_text(json.dumps(grammar, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
