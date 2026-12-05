#!/usr/bin/env python3
"""Generate synthetic, disjoint Russian PCM fixtures outside the source tree."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import wave

import numpy as np
import onnxruntime
from piper import PiperVoice, SynthesisConfig

SPEC = Path(__file__).with_name("fixtures") / "russian" / "manifest.json"
RATE = 16000


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def silence(ms):
    return np.zeros(ms * RATE // 1000, dtype=np.float32)


def render(voice, text, scale):
    config = SynthesisConfig(length_scale=scale, noise_scale=0, noise_w_scale=0)
    chunks = list(voice.synthesize(text, syn_config=config))
    native = np.concatenate([chunk.audio_float_array for chunk in chunks]).astype("<f4")
    resampled = subprocess.check_output([
        "ffmpeg", "-v", "error", "-f", "f32le", "-ar", str(chunks[0].sample_rate),
        "-ac", "1", "-i", "pipe:0", "-ar", str(RATE), "-f", "f32le", "pipe:1",
    ], input=native.tobytes())
    return trim(np.frombuffer(resampled, dtype="<f4"))


def trim(samples):
    active = np.flatnonzero(np.abs(samples) > np.max(np.abs(samples)) * 0.01)
    if len(active) == 0:
        raise ValueError("Synthesizer produced no active samples")
    return samples[max(0, active[0] - 160):active[-1] + 161]


def espeak_render(binary, voice, text, scale):
    payload = subprocess.check_output([
        binary, "-v", voice, "-s", str(round(168 / scale)), "--stdout", text,
    ])
    with wave.open(io.BytesIO(payload), "rb") as wav:
        if (wav.getnchannels(), wav.getsampwidth(), wav.getframerate()) != (1, 2, 22050):
            raise ValueError("Unexpected eSpeak NG format")
        native = np.frombuffer(wav.readframes(wav.getnframes()), dtype="<i2")
    output_size = (len(native) - 1) * RATE // 22050 + 1
    samples = np.interp(np.arange(output_size) * (22050 / RATE), np.arange(len(native)), native)
    return trim((samples / 32768).astype(np.float32))


def write_case(output, folder, name, body, leading, trailing, expected, **metadata):
    relative = Path(folder) / f"{name}.wav"
    path = output / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    pcm = np.rint(np.clip(np.concatenate((silence(leading), body, silence(trailing))),
                           -1, 32767 / 32768) * 32768).astype("<i2")
    with wave.open(str(path), "wb") as wav:
        wav.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        wav.writeframes(pcm.tobytes())
    return dict(id=f"{folder}/{name}", file=relative.as_posix(), sha256=sha(path),
                samples=len(pcm), expected=expected, leading_ms=leading,
                speech_end_sample=leading * RATE // 1000 + len(body), **metadata)


def generate(spec, split, voices, output, espeak):
    config = spec["splits"][split]
    if config.get("engine") == "espeak-ng":
        version = subprocess.check_output([espeak, "--version"], text=True)
        if version.split()[3] != config["version"]:
            raise ValueError("Use the pinned eSpeak NG version for p2-control")
        names = config["voices"]

        def synthesize(index, text, scale):
            return espeak_render(espeak, names[index % len(names)], text, scale)
    else:
        name = config["voice"]
        model = voices / f"{name}-ru_RU-{name}-medium.onnx"
        model_config = model.with_suffix(".onnx.json")
        if sha(model) != config["model_sha256"] or sha(model_config) != config["config_sha256"]:
            raise ValueError(f"Unexpected Piper model or configuration for {name}")
        names = [name]
        voice = PiperVoice.load(model, config_path=model_config)

        def synthesize(index, text, scale):
            return render(voice, text, scale)
    seed = config["seed"]
    rng = np.random.default_rng(seed)
    rows = []
    for action, command in spec["commands"].items():
        for condition in spec["conditions"]:
            for i in range(config["seeds_per_condition"]):
                scale = {"ordinary": 0.90, "slow": 1.38, "pause": 1.10,
                         "noise": 0.98, "quiet_fast": 0.72}[condition] + i * 0.026
                gap_ms = None
                if condition == "pause":
                    gap_ms = config["gap_ms"][i]
                    left, right = (synthesize(i, part, scale) for part in command["parts"])
                    body = np.concatenate((left, silence(gap_ms), right))
                else:
                    body = synthesize(i, command["text"], scale)
                body = body * (0.09 + i * 0.009 if condition == "quiet_fast" else 0.55)
                snr = None
                if condition == "noise":
                    snr = (5, 10, 15, 20)[i % 4]
                    noise = rng.standard_normal(len(body), dtype=np.float32)
                    body += noise * (np.sqrt(np.mean(body ** 2) / np.mean(noise ** 2))
                                     * 10 ** (-snr / 20))
                rows.append(write_case(output, split, f"{action}-{condition}-{i+1:02}",
                                       body, 480 + i * 7, 1600, action, kind=condition,
                                       voice=names[i % len(names)], length_scale=scale,
                                       gap_ms=gap_ms, snr_db=snr))
    for i, text in enumerate(config.get("negative_texts", spec["negative_texts"])):
        rows.append(write_case(output, split, f"negative-{i+1:02}",
                               synthesize(i, text, 1.0 + i % 4 * 0.11) * 0.55,
                               500, 1600, "none", kind="negative", voice=names[i % len(names)]))
    for i, snr_style in enumerate((0.0, 0.002, 0.016, 0.055)):
        # Keep silence controls distinct without introducing noise into the quiet control.
        offset = 3200 if split == "p2-control" else (seed % 2) * 1600
        size = 96000 + i * 8000 + offset
        body = rng.standard_normal(size, dtype=np.float32) * snr_style
        rows.append(write_case(output, split, f"background-{i+1:02}", body, 200, 1000,
                               "none", kind="silence" if not snr_style else "background"))
    neutral = synthesize(0, config.get("continuous_text", "Сегодня пасмурно и немного ветрено."), 1.0) * 0.55
    targets = [synthesize(0, c["text"], 1.0) * 0.55 for c in spec["commands"].values()]
    for i, length_ms in enumerate((7700, 8000, 10000, 14500)):
        sequence = np.concatenate((neutral, silence(65), targets[i % len(targets)], silence(65)))
        body = np.tile(sequence, 1 + length_ms * 16 // len(sequence))[:length_ms * 16]
        rows.append(write_case(output, split, f"continuous-{length_ms}", body, 500, 1600,
                               "none", kind="continuous", voice=names[0]))
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--voices", type=Path, required=True)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--espeak", default="espeak-ng", help="Pinned eSpeak NG command for p2-control")
    parser.add_argument("--split", action="append", choices=("tuning", "holdout", "p2-control"))
    args = parser.parse_args()
    onnxruntime.disable_telemetry_events()
    spec = json.loads(SPEC.read_text(encoding="utf-8"))
    corpus = {split: generate(spec, split, args.voices, args.out, args.espeak)
              for split in dict.fromkeys(args.split or spec["splits"])}
    for split, rows in corpus.items():
        frozen_hash = spec["splits"][split].get("audio_inventory_sha256")
        if frozen_hash:
            inventory = "".join(f"{row['sha256']}  {row['file']}\n" for row in rows).encode("utf-8")
            if hashlib.sha256(inventory).hexdigest() != frozen_hash:
                raise ValueError(f"Generated PCM differs from frozen corpus {split}")
    hashes = [row["sha256"] for rows in corpus.values() for row in rows]
    if len(set(hashes)) != len(hashes):
        raise ValueError("Unexpected duplicate PCM across corpus cases")
    manifest = dict(schema=1, source_sha256=sha(SPEC), **{key: spec[key] for key in
                    ("base_commit", "format", "piper_voice_revision")}, splits=corpus)
    (args.out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print({split: len(rows) for split, rows in corpus.items()})


if __name__ == "__main__":
    main()
