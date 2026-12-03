#!/usr/bin/env python3
"""Generate 84 bounded offline Russian time clips using the pinned audition voice."""
import hashlib, os, pathlib, wave
from piper import PiperVoice, SynthesisConfig
model=pathlib.Path(os.environ["CLOCK_VOICE_DIR"])/"ru_RU-dmitri-medium.onnx"
for path,digest in [(model,"9ed9941bac7373f2ec1be36627e0e71a349a59ca5522d4363fd50701db05193a"),(pathlib.Path(str(model)+".json"),"c3741c9c1558fc38e902fd80d39155c32a7d019d7d17e3a43eac66b7bd3fbe09")]:
    assert hashlib.sha256(path.read_bytes()).hexdigest()==digest, str(path)
voice=PiperVoice.load(str(model))
out=pathlib.Path("app/src/main/res/raw")
out.mkdir(parents=True,exist_ok=True)
ones=["ноль","один","два","три","четыре","пять","шесть","семь","восемь","девять","десять","одиннадцать","двенадцать","тринадцать","четырнадцать","пятнадцать","шестнадцать","семнадцать","восемнадцать","девятнадцать"]
tens=["","","двадцать","тридцать","сорок","пятьдесят"]
def number(n,female=False):
    if n<20:
        return {1:"одна",2:"две"}.get(n,ones[n]) if female else ones[n]
    return tens[n//10]+(" "+number(n%10,female) if n%10 else "")
def noun(n, forms):
    return forms[2] if 11<=n%100<=14 else forms[0] if n%10==1 else forms[1] if 2<=n%10<=4 else forms[2]
def synth(name,text):
    p=out/(name+".wav")
    with wave.open(str(p),"wb") as w:
        voice.synthesize_wav(text,w,syn_config=SynthesisConfig(length_scale=1.40,noise_scale=0.45,noise_w_scale=0.33,volume=0.9))
    with wave.open(str(p),"rb") as w:
        duration=w.getnframes()/w.getframerate()
        assert 0<duration<4.8,(name,duration)
    print(name,text,round(duration,2))
for h in range(24):
    synth(f"clock_h{h:02d}", "Сейчас "+number(h)+" "+noun(h,["час","часа","часов"])+".")
for m in range(60):
    synth(f"clock_m{m:02d}",number(m,True)+" "+noun(m,["минута","минуты","минут"])+", сэр.")
