#!/usr/bin/env python3
"""Generate a separate local-only Denis Neutral Android resource prototype."""
import argparse
import hashlib
import json
import math
import tempfile
import wave
from importlib.metadata import version
from pathlib import Path

MODEL_SHA = "879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841"
CONFIG_SHA = "5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb"
RATE = 22050
ONES = "ноль один два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать".split()
TENS = {2: "двадцать", 3: "тридцать", 4: "сорок", 5: "пятьдесят"}


def number(n, feminine=False):
    if not 0 <= n < 60:
        raise ValueError("number out of range")
    if n < 20:
        return {1: "одна", 2: "две"}.get(n, ONES[n]) if feminine else ONES[n]
    return TENS[n // 10] + (" " + number(n % 10, feminine) if n % 10 else "")


def noun(n, forms):
    return forms[2] if 11 <= n % 100 <= 14 else forms[0] if n % 10 == 1 else forms[1] if 2 <= n % 10 <= 4 else forms[2]


def inventory():
    yield "jarvis_greeting", "К вашим услугам, сэр.", 3.4
    for h in range(24):
        yield f"clock_h{h:02d}", "Сейчас " + number(h) + " " + noun(h, ("час", "часа", "часов")) + ".", 4.8
    for m in range(60):
        yield f"clock_m{m:02d}", number(m, True) + " " + noun(m, ("минута", "минуты", "минут")) + ", сэр.", 4.8


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def validate(path, limit):
    with wave.open(str(path), "rb") as w:
        frames = w.getnframes()
        if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE) or not 0 < frames < limit * RATE:
            raise ValueError("Invalid audio format or duration")
        pcm = w.readframes(frames)
        if len(pcm) != frames * 2 or not any(pcm):
            raise ValueError("Truncated or silent audio")
    return {"file": path.name, "sha256": sha(path), "duration_ms": round(frames * 1000 / RATE, 3)}


def greeting_tone(path):
    import struct
    with wave.open(str(path), "rb") as w:
        if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE):
            raise ValueError("Invalid greeting format")
        speech = w.readframes(w.getnframes())
    tone = bytearray()
    for i in range(int(RATE * .17)):
        t = i / RATE
        envelope = max(0, min(1, t / .012, (.17 - t) / .025))
        tone.extend(struct.pack("<h", int(4400 * envelope * math.sin(2 * math.pi * 880 * t))))
    with wave.open(str(path), "wb") as w:
        w.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        w.writeframes(tone + b"\0\0" * int(RATE * .08) + speech)


def generate(out, render):
    if out.exists():
        raise ValueError("Output must be a new directory")
    out.parent.mkdir(parents=True, exist_ok=True)
    # Publish only a complete validated set; existing app resources are never touched.
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        stage = Path(tmp) / "pack"
        raw = stage / "raw"
        raw.mkdir(parents=True)
        rows = []
        for name, text, limit in inventory():
            path = raw / (name + ".wav")
            render(text, path)
            if name == "jarvis_greeting":
                validate(path, limit)
                greeting_tone(path)
            rows.append(validate(path, limit))
        (stage / "manifest.json").write_text(json.dumps({"schema": 1, "voice": "denis-neutral", "model_sha256": MODEL_SHA, "config_sha256": CONFIG_SHA, "clips": rows}, indent=2) + "\n", encoding="utf-8")
        if out.exists():
            raise ValueError("Output already exists")
        stage.rename(out)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--model-dir", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--local-research", action="store_true", help="Acknowledge this pinned voice has not been cleared for redistribution")
    a = p.parse_args()
    if not a.local_research:
        p.error("Local research only: redistribution clearance is pending")
    if a.out.exists():
        p.error("Output must be a new directory")
    model = a.model_dir / "ru_RU-denis-medium.onnx"
    config = Path(str(model) + ".json")
    if (sha(model), sha(config)) != (MODEL_SHA, CONFIG_SHA):
        p.error("Model/config hash mismatch")
    if version("piper-tts") != "1.8.0" or version("onnxruntime") != "1.32.0":
        p.error("Use pinned Voice Lab dependencies")
    from piper import PiperVoice, SynthesisConfig
    voice = PiperVoice.load(str(model))
    settings = SynthesisConfig(length_scale=1.0, noise_scale=0.667, noise_w_scale=0.8, volume=0.9)
    def render(text, path):
        with wave.open(str(path), "wb") as w:
            voice.synthesize_wav(text, w, syn_config=settings)
    generate(a.out, render)
    print("85 validated local research resources generated")


if __name__ == "__main__":
    main()
