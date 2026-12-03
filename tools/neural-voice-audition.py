#!/usr/bin/env python3
"""Generate fixed, non-personal audition text. No user audio or voice cloning."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import statistics
import time
import wave
import array
import math

PHRASES = [
    "К вашим услугам, сэр.",
    "Разумеется, сэр. Уже выполняю.",
    "Сейчас двадцать один час тридцать пять минут.",
    "Проверка завершена. Все системы работают в штатном режиме.",
    "Не удалось выполнить команду. Повторить попытку?",
]
ROOT = Path(os.environ["RUNNER_TEMP"]) / "voices"
OUT = Path("voice-samples")
OUT.mkdir(parents=True, exist_ok=True)

def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1024 * 1024), b""):
            h.update(b)
    return h.hexdigest()

def pcm_samples(path):
    with wave.open(str(path), "rb") as f:
        assert f.getnchannels() == 1 and f.getsampwidth() == 2
        rate = f.getframerate()
        data = array.array("h", f.readframes(f.getnframes()))
    assert len(data) > 0
    return rate, data

def normalize(data):
    peak = max(abs(x) for x in data)
    if peak == 0:
        raise ValueError("Silent sample")
    # Equalize approximate active-speech RMS; keep enough peak headroom.
    active = [x for x in data if abs(x) > peak * 0.04]
    rms = math.sqrt(sum(x*x for x in active)/len(active))
    gain = min(2500/rms, 28000/peak)
    return array.array("h", (round(x*gain) for x in data))

def audition(name, synth, provenance):
    rates, chunks, times, durations = [], [], [], []
    for i, phrase in enumerate(PHRASES):
        path = ROOT / f"{name}-{i}.wav"
        start = time.perf_counter()
        synth(phrase, path)
        elapsed = time.perf_counter() - start
        rate, samples = pcm_samples(path)
        seconds = len(samples)/rate
        assert 0.3 < seconds < 25, (name, phrase, seconds)
        rates.append(rate)
        chunks.append(normalize(samples))
        times.append(elapsed)
        durations.append(seconds)
        path.unlink()
    assert len(set(rates)) == 1
    rate = rates[0]
    out = OUT / (name + ".wav")
    with wave.open(str(out), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        for i, chunk in enumerate(chunks):
            if i:
                w.writeframes(bytes(int(rate*0.65)*2))
            w.writeframes(chunk.tobytes())
    info = dict(voice=name, phrases=PHRASES, sample_rate=rate, synthesis_seconds=times,
                speech_seconds=durations, median_real_time_factor=statistics.median(
                    t/d for t,d in zip(times,durations)), platform=platform.platform(),
                provenance=provenance, audio_sha256=sha(out))
    (OUT/(name+".json")).write_text(json.dumps(info, ensure_ascii=False, indent=2)+"\n",encoding="utf-8")
    print(json.dumps(info,ensure_ascii=False),flush=True)

def piper():
    from piper import PiperVoice, SynthesisConfig
    for name in ("dmitri","denis","ruslan"):
        model = ROOT / f"ru_RU-{name}-medium.onnx"
        config = Path(str(model)+".json")
        voice = PiperVoice.load(str(model))
        def synth(text, path):
            with wave.open(str(path),"wb") as w:
                voice.synthesize_wav(text,w,syn_config=SynthesisConfig(
                    length_scale=1.25,noise_scale=0.45,noise_w_scale=0.33,volume=0.9))
        audition("piper-"+name,synth,{"model":model.name,"bytes":model.stat().st_size,
            "sha256":sha(model),"config_sha256":sha(config),"engine":"piper-tts 1.8.0",
            "source":"https://huggingface.co/rhasspy/piper-voices",
            "length_scale":1.25})

def silero():
    import torch
    torch.set_num_threads(2)
    model_path=ROOT/"v5_5_ru.pt"
    model=torch.package.PackageImporter(str(model_path)).load_pickle("tts_models","model")
    model.to(torch.device("cpu"))
    for speaker in ("eugene","aidar"):
        def synth(text,path):
            audio=model.apply_tts(text=text,speaker=speaker,sample_rate=24000)
            samples=audio.detach().cpu().clamp(-1,1).mul(32767).round().to(torch.int16).numpy()
            with wave.open(str(path),"wb") as w:
                w.setnchannels(1);w.setsampwidth(2);w.setframerate(24000);w.writeframes(samples.tobytes())
        audition("silero-"+speaker,synth,{"model":"v5_5_ru","bytes":model_path.stat().st_size,
            "sha256":sha(model_path),"engine":"PyTorch "+torch.__version__,
            "source":"https://models.silero.ai/models/tts/ru/v5_5_ru.pt",
            "license":"CC BY-NC-SA 4.0; Silero Team; noncommercial evaluation only"})

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("engine",choices=["piper","silero"])
    args=parser.parse_args()
    ROOT.mkdir(parents=True,exist_ok=True)
    if args.engine=="piper":
        piper()
    else:
        silero()
