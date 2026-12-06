#!/usr/bin/env python3
"""Generate generic, fixed speech assets at build time; no Telegram or user data."""
import hashlib
import os
import pathlib
import tempfile
import wave
from piper import PiperVoice, SynthesisConfig

model=pathlib.Path(os.environ["CLOCK_VOICE_DIR"])/"ru_RU-dmitri-medium.onnx"
for path,digest in [(model,"9ed9941bac7373f2ec1be36627e0e71a349a59ca5522d4363fd50701db05193a"),(pathlib.Path(str(model)+".json"),"c3741c9c1558fc38e902fd80d39155c32a7d019d7d17e3a43eac66b7bd3fbe09")]:
    assert hashlib.sha256(path.read_bytes()).hexdigest()==digest, str(path)
voice=PiperVoice.load(str(model))
config=SynthesisConfig(length_scale=1.12,noise_scale=0.45,noise_w_scale=0.33,volume=0.9)
out=pathlib.Path("app/build/generated/tdlib/assets/inbox-voice")
out.mkdir(parents=True,exist_ok=True)
for path in out.glob("*.pcm"): path.unlink()
ones="ноль один два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать".split()
tens=["","","двадцать","тридцать","сорок","пятьдесят","шестьдесят","семьдесят","восемьдесят","девяносто"]
def number(n):
    if n==100: return "сто"
    if n<20: return ones[n]
    return tens[n//10]+(" "+ones[n%10] if n%10 else "")
def noun(n, forms):
    return forms[2] if 11<=n%100<=14 else forms[0] if n%10==1 else forms[1] if 2<=n%10<=4 else forms[2]
clips={
    "sir":"Сэр.",
    "arrival":"Сэр. Новое сообщение в Телеграме.",
    "partial":"Внимание. Данные пока неполные.",
    "zero":"По доступным данным, непрочитанных личных сообщений нет.",
    "sender_unknown":"Имя этого собеседника указано в закрытом списке.",
    "more_name":"Полное имя в списке.",
    "more":"Остальные собеседники в закрытом списке.",
    "messages_over":"Более ста сообщений. Точное количество в списке.",
    "chats_over":"Более ста собеседников.",
}
for n in range(101):
    clips["m"+str(n)]=number(n)+" "+noun(n,["сообщение","сообщения","сообщений"])+"."
    clips["c"+str(n)]=number(n)+" "+noun(n,["диалог","диалога","диалогов"])+"."
names="александр алексей андрей анна антон артём артем борис вадим валентин валентина валерий вера виктор виктория владимир владислав вячеслав галина георгий григорий дарья денис дмитрий евгений евгения екатерина елена елизавета игорь иван илья инна ирина кирилл константин кристина ксения лариса леонид людмила максим мария марина михаил надежда наталья никита николай олег ольга павел пётр петр роман светлана семён семен сергей софия станислав татьяна тимофей юлия юрий яна алёна алена алина алиса анатолий ангелина анжелика анфиса аркадий арсен артур богдан вадим василий венера виталий геннадий герман глеб данил данила даниил диана егор зоя камилла карина клим лаврентий лев лилия любовь мая майя маргарита матвей милана мирон наталия нелли нина оксана олеся полина раиса регина ринат руслан савелий семён снежана стелла тамара ульяна фёдор федор эдуард элина элла эмиль юлиан якoв саша алёша алеша лёша леша дима миша паша петя серёжа сережа ваня коля вова витя таня катя маша лена оля наташа юля ира света настя настасья анастасия настенька аня женя ксюша максимка андрюша"
for word in set(names.split()):
    if not all("а"<=c<="я" or c=="ё" for c in word): continue
    clips["w"+"".join("_"+format(ord(a),"x") for a in word)]=word.capitalize()+"."
with tempfile.TemporaryDirectory() as tmp:
    wav=pathlib.Path(tmp)/"clip.wav"
    for k,text in sorted(clips.items()):
        with wave.open(str(wav),"wb") as w:
            voice.synthesize_wav(text,w,syn_config=config)
        with wave.open(str(wav),"rb") as r:
            assert (r.getnchannels(),r.getsampwidth(),r.getframerate())==(1,2,22050),(k,r.getframerate())
            pcm=r.readframes(r.getnframes())
        assert 0<len(pcm)<=22050*2*8,(k,len(pcm))
        (out/(k+".pcm")).write_bytes(pcm)
print("Fixed natural-voice inbox assets:",len(clips))
