#!/usr/bin/env python3
"""Build immutable synthetic core-ASR fixtures; never capture or route live speech."""
import argparse
import hashlib
import io
import json
import math
import random
import struct
import tempfile
import wave
from pathlib import Path

TEXT = {
    'wake': 'Привет, Джарвис.',
    'time2': 'Джарвис, сколько времени?',
    'time3': 'Джарвис, который час?',
    'date': 'Джарвис, какая сегодня дата?',
    'ready': 'Джарвис, ты здесь?',
    'wrong_name': 'Привет, Денис.',
    'name_only': 'Джарвис.',
    'quoted': 'Он сказал: привет, Джарвис, и ушёл.',
    'negation': 'Джарвис, не говори время.',
    'conflict': 'Джарвис, который час и какая сегодня дата?',
    'background': 'Сегодня утром на улице было прохладно.',
    'telegram_paused': 'Джарвис, проверь сообщения.',
}
POSITIVE = ('wake', 'time2', 'time3', 'date', 'ready')
CONDITIONS = ('ordinary', 'slow', 'pause', 'noise', 'quiet_fast')
MODELS = {
    'tuning': ('denis', 630101, '879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841', '5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb'),
    'holdout': ('dmitri', 630201, '9ed9941bac7373f2ec1be36627e0e71a349a59ca5522d4363fd50701db05193a', 'c3741c9c1558fc38e902fd80d39155c32a7d019d7d17e3a43eac66b7bd3fbe09'),
}
RATE = 16000


def digest(data):
    return hashlib.sha256(data).hexdigest()


def read_pcm(data):
    with wave.open(io.BytesIO(data), 'rb') as w:
        n = w.getnframes()
        rate = w.getframerate()
        if (w.getnchannels(), w.getsampwidth(), rate) != (1, 2, 22050) or not 0 < n <= rate * 15:
            raise ValueError('Invalid source PCM')
        pcm = w.readframes(n)
    if len(pcm) != n * 2 or not any(pcm):
        raise ValueError('Silent or truncated source PCM')
    return struct.unpack('<' + 'h' * n, pcm)


def resample(samples, factor):
    size = max(1, round(len(samples) * RATE / 22050 / factor))
    step = 22050 * factor / RATE
    out = []
    for i in range(size):
        pos = min(i * step, len(samples) - 1)
        j = int(pos)
        out.append(round(samples[j] + (samples[min(j+1, len(samples)-1)] - samples[j]) * (pos-j)))
    return out


def transform(parts, condition, seed):
    rng = random.Random(seed)
    speed = (0.78 if condition == 'slow' else 1.18 if condition == 'quiet_fast' else 1.0) * rng.uniform(.97, 1.03)
    gain = rng.uniform(.75, .95) * (.22 if condition == 'quiet_fast' else 1)
    pcm = []
    for i, part in enumerate(parts):
        if i:
            pcm.extend([0] * round(RATE * rng.uniform(.36, .64)))
        pcm.extend(round(x * gain) for x in resample(part, speed))
    if condition == 'noise':
        rms = math.sqrt(sum(x*x for x in pcm) / len(pcm))
        sigma = rms / 10**(rng.uniform(8, 18)/20)
        pcm = [round(x + rng.gauss(0, sigma)) for x in pcm]
    pcm = [0]*3200 + pcm + [0]*16000
    return struct.pack('<' + 'h'*len(pcm), *(max(-32768, min(32767, x)) for x in pcm))


def build(split, out, render):
    if out.exists():
        raise ValueError('Output already exists')
    voice, seed, model_sha, config_sha = MODELS[split]
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        stage = Path(tmp) / 'corpus'
        stage.mkdir()
        rows = []
        for label, text in TEXT.items():
            whole = read_pcm(render(text))
            words = text.split(maxsplit=1)
            paused = [read_pcm(render(x)) for x in words] if len(words)==2 else [whole]
            for condition in CONDITIONS:
                for i in range(8):
                    trial = f'{label}:{condition}:{i}'
                    salt = int.from_bytes(hashlib.sha256(trial.encode()).digest()[:8], 'big')
                    pcm = transform(paused if condition=='pause' else [whole], condition, seed+salt)
                    name = trial.replace(':', '_') + '.wav'
                    path = stage / name
                    with wave.open(str(path), 'wb') as w:
                        w.setparams((1, 2, RATE, 0, 'NONE', 'not compressed'))
                        w.writeframes(pcm)
                    rows.append({'id': trial, 'file': name, 'sha256': digest(path.read_bytes()),
                                 'expected': label if label in POSITIVE else None})
        manifest = {'schema': 1, 'split': split, 'voice': voice, 'seed': seed,
                    'model_sha256': model_sha, 'config_sha256': config_sha, 'trials': rows,
                    'limitations': 'Eight seeded acoustic transforms share synthesized source speech; slow/fast resampling also changes pitch. One-word pause case has no internal pause.'}
        raw = (json.dumps(manifest, ensure_ascii=False, sort_keys=True, indent=2)+'\n').encode()
        (stage/'manifest.json').write_bytes(raw)
        if out.exists():
            raise ValueError('Output already exists')
        stage.rename(out)
    return digest(raw)


def main():
    from importlib.metadata import version
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--split', choices=MODELS, required=True)
    p.add_argument('--model-dir', type=Path, required=True)
    p.add_argument('--out', type=Path, required=True)
    a = p.parse_args()
    voice, _, model_sha, config_sha = MODELS[a.split]
    model = a.model_dir/f'ru_RU-{voice}-medium.onnx'
    config = Path(str(model)+'.json')
    if (digest(model.read_bytes()), digest(config.read_bytes())) != (model_sha, config_sha):
        p.error('Pinned model/config mismatch')
    if version('piper-tts')!='1.8.0' or version('onnxruntime')!='1.32.0':
        p.error('Pinned dependencies required')
    from piper import PiperVoice, SynthesisConfig
    engine = PiperVoice.load(str(model))
    settings = SynthesisConfig(length_scale=1.0, noise_scale=.667, noise_w_scale=.8, volume=.9)
    def render(text):
        buf = io.BytesIO()
        with wave.open(buf, 'wb') as w:
            engine.synthesize_wav(text, w, syn_config=settings)
        return buf.getvalue()
    print('corpus_sha256='+build(a.split, a.out, render))


if __name__ == '__main__':
    main()
