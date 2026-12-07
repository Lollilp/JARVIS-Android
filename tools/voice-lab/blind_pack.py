#!/usr/bin/env python3
"""Build a blind, level-matched audition from four verified Voice Lab reports."""
import argparse
import hashlib
import json
import math
import random
import sys
import wave
from array import array
from pathlib import Path

CANDIDATES = tuple(f"{voice}-{profile}" for voice in ("dmitri", "denis")
                   for profile in ("baseline", "neutral"))
RATE = 22050


def read_clip(path, digest):
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError("Clip digest mismatch")
    with wave.open(str(path), "rb") as w:
        n = w.getnframes()
        if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE) or not 0 < n <= RATE * 30:
            raise ValueError("Unsupported clip format")
        pcm = array("h", w.readframes(n))
    if len(pcm) != n:
        raise ValueError("Truncated clip")
    if sys.byteorder != "little":
        pcm.byteswap()
    rms = math.sqrt(sum(x*x for x in pcm) / n)
    peak = max(abs(x) for x in pcm)
    if not rms:
        raise ValueError("Silent clip")
    gain = min(32768 * 10**(-23/20) / rms, 32767 * 10**(-1/20) / peak)
    result = array("h", (round(x*gain) for x in pcm))
    if sys.byteorder != "little":
        result.byteswap()
    return result.tobytes()


def build(source, out):
    if out.exists():
        raise ValueError("Output already exists")
    candidates = list(CANDIDATES)
    random.SystemRandom().shuffle(candidates)
    packs = {}
    for candidate in candidates:
        directory = source / candidate
        report = json.loads((directory / "report.json").read_text(encoding="utf-8"))
        voice, profile = candidate.split("-")
        if (report.get("schema"), report.get("engine"), report.get("voice"), report.get("profile")) != (1, "piper", voice, profile):
            raise ValueError("Candidate report mismatch")
        rows = report["clips"]
        if [row["id"] for row in rows] != list(range(1, 13)):
            raise ValueError("Incomplete or unordered clip inventory")
        parts = []
        for row in rows:
            filename = f"{row['id']:02d}.wav"
            if row["file"] != filename:
                raise ValueError("Unexpected clip name")
            parts.append(read_clip(directory / filename, row["sha256"]))
        packs[candidate] = (b"\x00\x00" * (RATE * 3 // 4)).join(parts)
    listening = out / "listening"
    listening.mkdir(parents=True)
    key = {}
    for letter, candidate in zip("ABCD", candidates):
        with wave.open(str(listening / f"Voice-{letter}.wav"), "wb") as w:
            w.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
            w.writeframes(packs[candidate])
        key[letter] = candidate
    (out / "key.json").write_text(json.dumps(key, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    build(args.input, args.out)
