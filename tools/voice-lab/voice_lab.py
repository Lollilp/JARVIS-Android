#!/usr/bin/env python3
"""Offline voice audition, no downloads. All utterances are synthetic fixtures."""
import argparse
import hashlib
import json
import math
import shutil
import subprocess
import time
import wave
from array import array
from importlib.metadata import version
from pathlib import Path

PHRASES = (
    "Доброе утро, сэр. Системы готовы к работе.",
    "Слушаю вас, сэр.",
    "Сейчас семь часов двадцать пять минут.",
    "Сегодня понедельник, седьмое декабря.",
    "Таймер установлен на две минуты.",
    "Будильник установлен на восемь часов тридцать минут.",
    "Уровень заряда батареи восемьдесят один процент.",
    "Команда не распознана. Повторите, пожалуйста.",
    "Проверка завершена. Ошибок не обнаружено.",
    "Вы уверены, сэр? Операция требует подтверждения.",
    "Замок закрыт. Откройте замок после проверки.",
    "Открываю Bluetooth и Wi-Fi. Проверяю USB.",
)
MODELS = {
    "dmitri": ("9ed9941bac7373f2ec1be36627e0e71a349a59ca5522d4363fd50701db05193a", "c3741c9c1558fc38e902fd80d39155c32a7d019d7d17e3a43eac66b7bd3fbe09"),
    "denis": ("879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841", "5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb"),
}


def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def wav_stats(path):
    with wave.open(str(path), "rb") as f:
        rate, frames = f.getframerate(), f.getnframes()
        if f.getnchannels() != 1 or f.getsampwidth() != 2 or not 0 < frames <= rate * 30:
            raise ValueError("Expected bounded mono PCM16 WAV")
        data = array("h", f.readframes(frames))
    if len(data) != frames:
        raise ValueError("Truncated WAV")
    if __import__("sys").byteorder != "little":
        data.byteswap()
    peak = max(abs(x) for x in data)
    if peak == 0:
        raise ValueError("Silent WAV")
    return {"sample_rate": rate, "duration_s": round(frames / rate, 4),
            "peak_fraction": round(peak / 32768, 5),
            "clipped_samples": sum(x in (-32768, 32767) for x in data),
            "rms_fraction": round(math.sqrt(sum(x*x for x in data) / frames) / 32768, 5)}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--engine", choices=("piper", "espeak"), required=True)
    p.add_argument("--voice", choices=tuple(MODELS), default="dmitri")
    p.add_argument("--profile", choices=("baseline", "neutral"), default="baseline")
    p.add_argument("--model-dir", type=Path)
    p.add_argument("--out", type=Path, required=True)
    a = p.parse_args()
    if a.out.exists():
        p.error("Output must be a new directory")
    start = time.perf_counter()
    if a.engine == "piper":
        if a.model_dir is None:
            p.error("Piper requires verified local model files")
        model = a.model_dir / f"ru_RU-{a.voice}-medium.onnx"
        config = Path(str(model) + ".json")
        if (sha(model), sha(config)) != MODELS[a.voice]:
            p.error("Pinned model/config hash mismatch")
        if version("piper-tts") != "1.8.0" or version("onnxruntime") != "1.32.0":
            p.error("Use the pinned project Python dependencies")
        from piper import PiperVoice, SynthesisConfig
        voice = PiperVoice.load(str(model))
        settings = (SynthesisConfig(length_scale=1.40, noise_scale=0.45, noise_w_scale=0.33, volume=0.9)
                    if a.profile == "baseline" else SynthesisConfig(length_scale=1.0, noise_scale=0.667, noise_w_scale=0.8, volume=0.9))
        identity = {"engine": "piper", "voice": a.voice, "profile": a.profile,
                    "piper_version": version("piper-tts"), "onnxruntime_version": version("onnxruntime"),
                    "model_sha256": MODELS[a.voice][0], "config_sha256": MODELS[a.voice][1]}
        def render(text, path):
            with wave.open(str(path), "wb") as f:
                voice.synthesize_wav(text, f, syn_config=settings)
    else:
        exe = shutil.which("espeak")
        if not exe:
            p.error("eSpeak control unavailable")
        identity = {"engine": "espeak", "voice": "ru", "version": subprocess.check_output([exe, "--version"], text=True).splitlines()[0],
                    "profile": "negative-control"}
        def render(text, path):
            subprocess.run([exe, "-v", "ru", "-w", str(path), text], check=True, timeout=30, capture_output=True)
    startup_ms = round((time.perf_counter() - start) * 1000, 3)
    a.out.mkdir(parents=True, exist_ok=False)
    rows = []
    for i, text in enumerate(PHRASES, 1):
        path = a.out / f"{i:02d}.wav"
        start = time.perf_counter()
        render(text, path)
        elapsed = time.perf_counter() - start
        stats = wav_stats(path)
        rows.append({"id": i, "file": path.name, "sha256": sha(path),
                     "render_ms": round(elapsed * 1000, 3),
                     "rtf": round(elapsed / stats["duration_s"], 5), **stats})
    report = {"schema": 1, **identity, "startup_ms": startup_ms, "clips": rows,
              "limitations": "Host wall-clock including adapter overhead; not Android latency or voice quality."}
    (a.out / "report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"Rendered and validated {len(rows)} clips; report.json written")


if __name__ == "__main__":
    main()
