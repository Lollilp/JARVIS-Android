#!/usr/bin/env python3
"""Only fixed synthetic phrases/names/letters; never reads Telegram data."""
import pathlib, subprocess, tempfile, wave
out=pathlib.Path("app/build/generated/tdlib/assets/inbox-voice")
out.mkdir(parents=True,exist_ok=True)
clips={"sir":"Сэр.","partial":"Данные неполные, синхронизация или ограничение списка.","messages":"Сообщений:","chats":"Собеседников:","sender":"Собеседник:","spell":"По буквам:","more_name":"Полное имя в списке.","more":"Остальные собеседники в списке."}
for n in range(101): clips["n"+str(n)]=str(n)
letters="абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
spoken="а бэ вэ гэ дэ е ё жэ зэ и и-краткое ка эль эм эн о пэ эр эс тэ у эф ха цэ че ша ща твёрдый-знак ы мягкий-знак э ю я".split()
assert len(letters)==len(spoken)
for a,b in zip(letters,spoken): clips["l"+format(ord(a),"x")]=b
for a,b in zip("abcdefghijklmnopqrstuvwxyz","эй би си ди и эф джи эйч ай джей кей эл эм эн оу пи кью ар эс ти ю ви дабл-ю экс уай зи".split()):
    clips["l"+format(ord(a),"x")]=b
names="александр алексей андрей анна антон артём артем борис вадим валентин валентина валерий вера виктор виктория владимир владислав вячеслав галина георгий григорий дарья денис дмитрий евгений евгения екатерина елена елизавета игорь иван илья инна ирина кирилл константин кристина ксения лариса леонид людмила максим мария марина михаил надежда наталья никита николай олег ольга павел пётр петр роман светлана семён семен сергей софия станислав татьяна тимофей юлия юрий яна"
for word in names.split(): clips["w"+"".join("_"+format(ord(a),"x") for a in word)]=word
with tempfile.TemporaryDirectory() as tmp:
    wav=pathlib.Path(tmp)/"clip.wav"
    for k,text in clips.items():
        subprocess.run(["espeak-ng","-v","ru","-s","175","-p","35","-w",str(wav),text],check=True)
        with wave.open(str(wav),"rb") as r:
            assert (r.getnchannels(),r.getsampwidth(),r.getframerate())==(1,2,22050)
            pcm=r.readframes(r.getnframes())
        assert 0<len(pcm)<=22050*2*5
        (out/(k+".pcm")).write_bytes(pcm)
print("Fixed inbox speech clips:",len(clips))
