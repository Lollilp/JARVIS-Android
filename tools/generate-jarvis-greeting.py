#!/usr/bin/env python3
"""Build a fixed local greeting; no microphone or online TTS involved."""
import array
import math
import pathlib
import subprocess
import tempfile
import wave

out = pathlib.Path("app/src/main/res/raw/jarvis_greeting.wav")
out.parent.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory() as tmp:
    speech = pathlib.Path(tmp) / "speech.wav"
    subprocess.run(["espeak-ng", "-v", "ru", "-s", "170", "-p", "35",
                    "-w", str(speech), "К вашим услугам, сэр."], check=True)
    with wave.open(str(speech), "rb") as wav:
        assert wav.getnchannels() == 1 and wav.getsampwidth() == 2
        rate = wav.getframerate()
        voice = wav.readframes(wav.getnframes())
    tone = array.array("h")
    for i in range(int(rate * .17)):
        t = i / rate
        envelope = min(1, t / .012, (.17 - t) / .025)
        tone.append(int(4400 * max(0, envelope) * math.sin(2 * math.pi * 880 * t)))
    frames = tone.tobytes() + b"\0\0" * int(rate * .08) + voice
    assert len(frames) / (2 * rate) < 3.4, "Greeting exceeds playback budget"
    with wave.open(str(out), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(rate)
        wav.writeframes(frames)
    print("Local greeting generated:", len(frames) / (2 * rate), "seconds")
