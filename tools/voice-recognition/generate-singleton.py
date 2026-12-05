#!/usr/bin/env python3
"""Generate synthetic single-word activation probes separate from P0/P1 and P2 control."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import generate_russian_fixtures as pcm

NEGATIVES = (
    "Джервис.", "Жарвис.", "Джаред.", "Привет, Джарвис.", "Джарвис, сообщения.",
    "Я слышал слово Джарвис сегодня.", "Сообщения.", "Сервис.",
    "Джарвис, не читай.", "Привет, Марис.", "Покажи сообщения.", "Добрый день.",
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--voices", required=True, type=Path)
    parser.add_argument("--espeak", required=True)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    pcm.onnxruntime.disable_telemetry_events()
    spec = json.loads(pcm.SPEC.read_text(encoding="utf-8"))
    if subprocess.check_output([args.espeak, "--version"], text=True).split()[3] != "1.51":
        raise ValueError("Use eSpeak NG 1.51")
    rows = []
    rng = np.random.default_rng(506103)

    def render_cases(name, synthesize):
        for i in range(8):
            speed = 0.72 + i * 0.12
            body = synthesize("Джарвис.", speed) * (0.15 if i in (0, 7) else 0.55)
            kind = "ordinary"
            if i in (2, 5):
                kind = "noise"
                noise = rng.standard_normal(len(body), dtype=np.float32)
                body += noise * np.sqrt(np.mean(body ** 2) / np.mean(noise ** 2)) * 10 ** (-12 / 20)
            rows.append(pcm.write_case(args.out, "singleton", f"{name}-positive-{i+1:02}",
                                       body, 480 + i * 23, 1600, "local_only", kind=kind, voice=name))
        for i, text in enumerate(NEGATIVES):
            rows.append(pcm.write_case(args.out, "singleton", f"{name}-negative-{i+1:02}",
                                       synthesize(text, 0.87 + i % 5 * 0.14) * 0.55,
                                       540, 1600, "none", kind="negative", voice=name))

    for subset in ("tuning", "holdout"):
        voice_config = spec["splits"][subset]
        name = voice_config["voice"]
        model = args.voices / f"{name}-ru_RU-{name}-medium.onnx"
        config = model.with_suffix(".onnx.json")
        if pcm.sha(model) != voice_config["model_sha256"] or pcm.sha(config) != voice_config["config_sha256"]:
            raise ValueError(f"Unexpected Piper model: {name}")
        voice = pcm.PiperVoice.load(model, config_path=config)
        render_cases(name, lambda text, speed: pcm.render(voice, text, speed))
    render_cases("espeak-f3", lambda text, speed: pcm.espeak_render(args.espeak, "ru+f3", text, speed))
    for i, gain in enumerate((0.0, 0.005, 0.035)):
        body = rng.standard_normal(64000, dtype=np.float32) * gain
        rows.append(pcm.write_case(args.out, "singleton", f"background-{i+1:02}",
                                   body, 300, 1600, "none", kind="background"))
    if len({row["sha256"] for row in rows}) != len(rows):
        raise ValueError("Duplicate PCM in singleton corpus")
    (args.out / "manifest.json").write_text(json.dumps({"splits": {"singleton": rows}}, indent=2) + "\n",
                                            encoding="utf-8")


if __name__ == "__main__":
    main()
