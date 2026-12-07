#!/usr/bin/env python3
"""Stage verified Denis research audio as a separate Android resource directory."""
import argparse
import hashlib
import json
import tempfile
import wave
from pathlib import Path

MODEL_SHA = "879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841"
CONFIG_SHA = "5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb"
RATE = 22050
NAMES = {"jarvis_greeting.wav": 3.4, **{f"clock_h{i:02d}.wav": 4.8 for i in range(24)},
         **{f"clock_m{i:02d}.wav": 4.8 for i in range(60)}}


def stage(source, out):
    if out.exists():
        raise ValueError("Output must be a new directory")
    report = json.loads((source / "manifest.json").read_text(encoding="utf-8"))
    if (report.get("schema"), report.get("voice"), report.get("model_sha256"), report.get("config_sha256")) != (1, "denis-neutral", MODEL_SHA, CONFIG_SHA):
        raise ValueError("Unexpected voice provenance")
    rows = report["clips"]
    if len(rows) != len(NAMES) or {row["file"] for row in rows} != set(NAMES):
        raise ValueError("Unexpected clip inventory")
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        resource = Path(tmp) / "res"
        raw = resource / "raw"
        raw.mkdir(parents=True)
        for row in rows:
            name = row["file"]
            src = source / "raw" / name
            if src.stat().st_size > 250000:
                raise ValueError("Oversize clip")
            data = src.read_bytes()
            if hashlib.sha256(data).hexdigest() != row["sha256"]:
                raise ValueError("Clip digest mismatch")
            target = raw / ("denis_" + name)
            target.write_bytes(data)
            with wave.open(str(target), "rb") as w:
                n = w.getnframes()
                if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE) or not 0 < n < NAMES[name] * RATE:
                    raise ValueError("Unexpected PCM format or duration")
                pcm = w.readframes(n)
                if len(pcm) != 2 * n or not any(pcm):
                    raise ValueError("Silent or truncated clip")
        if out.exists():
            raise ValueError("Output must be a new directory")
        resource.rename(out)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--input", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    a = p.parse_args()
    stage(a.input, a.out)
    print("85 verified research resources staged; no APK generated")
