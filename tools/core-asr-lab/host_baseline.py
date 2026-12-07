#!/usr/bin/env python3
"""Host-only whole-utterance Vosk screen; not an Android VAD benchmark."""
import argparse
import json
import wave
from collections import Counter
from pathlib import Path
from corpus import MODELS, TEXT, POSITIVE, CONDITIONS, digest

BUILTINS = ('привет джарвис', 'джарвис ты здесь', 'джарвис диагностика', 'джарвис отбой')
DEVICE = ('джарвис сколько время', 'джарвис сколько времени', 'джарвис который час', 'джарвис какая сегодня дата', 'джарвис включи фонарь', 'джарвис выключи фонарь', 'джарвис открой камеру', 'джарвис открой настройки', 'джарвис тише', 'джарвис громче', 'джарвис режим ожидания', 'джарвис активируйся')
GPT = ('джарвис запусти джи пи ти', 'джарвис запусти джипити', 'джарвис запусти джипи ти', 'джарвис запусти гэ пэ тэ', 'джарвис запусти гпт', 'джарвис запусти чат')
GRAMMAR = (*BUILTINS, 'привет как дела', 'джарвис', 'добрый вечер джарвис', 'привет друг', 'привет джарвис включи музыку', 'привет жарко', 'привет алекс', 'привет сервис', 'что нового', 'доброе утро', 'привет', '[unk]', *DEVICE, *GPT)
ALLOWED = frozenset((*BUILTINS, *DEVICE, *GPT))
ROUTE = dict(zip((BUILTINS[0], DEVICE[1], DEVICE[2], DEVICE[3], BUILTINS[1]), POSITIVE))


def classify(pcm, decode):
    free = decode(pcm, None).strip()
    if not free:
        return [], 'FREE_EMPTY'
    if free not in ALLOWED:
        return [], 'FREE_NOT_ROUTABLE'
    restricted = decode(pcm, GRAMMAR).strip()
    if free != restricted:
        return [], 'RESTRICTED_MISMATCH'
    return [ROUTE.get(free, 'other')], 'ROUTED'


def run(source, decode):
    raw = (source/'manifest.json').read_bytes()
    m = json.loads(raw)
    if m.get('schema') != 1 or m.get('split') != 'tuning':
        raise ValueError('Only tuning split permitted before candidate selection')
    voice, seed, model_sha, config_sha = MODELS['tuning']
    if (m.get('voice'), m.get('seed'), m.get('model_sha256'), m.get('config_sha256')) != (voice, seed, model_sha, config_sha):
        raise ValueError('Unexpected corpus provenance')
    expected = {f'{p}:{c}:{i}': p if p in POSITIVE else None for p in TEXT for c in CONDITIONS for i in range(8)}
    rows = m['trials']
    if len(rows) != len(expected) or {r['id'] for r in rows} != set(expected):
        raise ValueError('Incomplete or duplicate trial inventory')
    results, reasons = [], Counter()
    for row in rows:
        tid = row['id']
        name = tid.replace(':', '_')+'.wav'
        if row['file'] != name or row['expected'] != expected[tid]:
            raise ValueError('Invalid trial metadata')
        path = source/name
        if path.stat().st_size > 960100 or digest(path.read_bytes()) != row['sha256']:
            raise ValueError('Invalid clip size or digest')
        with wave.open(str(path), 'rb') as w:
            n = w.getnframes()
            if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, 16000) or not 0 < n <= 480000:
                raise ValueError('Invalid clip format')
            pcm = w.readframes(n)
        if len(pcm) != n*2:
            raise ValueError('Truncated PCM')
        routes, reason = classify(pcm, decode)
        results.append({'id': tid, 'routes': routes})
        reasons[reason] += 1
    return {'schema': 1, 'split': 'tuning', 'variant': 'baseline', 'corpus_sha256': digest(raw), 'trials': results}, dict(reasons)


def main():
    from importlib.metadata import version
    from vosk import Model, KaldiRecognizer, SetLogLevel
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--corpus', type=Path, required=True)
    p.add_argument('--vosk-model', type=Path, required=True)
    p.add_argument('--out', type=Path, required=True)
    a = p.parse_args()
    if a.out.exists() or version('vosk') != '0.3.45':
        p.error('New output directory and pinned host Vosk required')
    SetLogLevel(-1)
    model = Model(str(a.vosk_model))
    def decode(pcm, grammar):
        rec = KaldiRecognizer(model, 16000, json.dumps(grammar, ensure_ascii=False)) if grammar else KaldiRecognizer(model, 16000)
        pieces = []
        for i in range(0, len(pcm), 8000):
            if rec.AcceptWaveform(pcm[i:i+8000]):
                pieces.append(json.loads(rec.Result()).get('text','').strip())
        pieces.append(json.loads(rec.FinalResult()).get('text','').strip())
        return ' '.join(x for x in pieces if x)
    result, reasons = run(a.corpus, decode)
    a.out.mkdir(parents=True, exist_ok=False)
    (a.out/'baseline.json').write_text(json.dumps(result, indent=2)+'\n')
    summary = {'scope': 'Linux host Vosk 0.3.45; complete audio, no VAD, built-in static gate only', 'reasons': reasons, 'positives': {}, 'negative_false_accepts': 0}
    for row in result['trials']:
        phrase = row['id'].split(':')[0]
        if phrase in POSITIVE:
            summary['positives'].setdefault(phrase, 0)
            summary['positives'][phrase] += row['routes'] == [phrase]
        else:
            summary['negative_false_accepts'] += bool(row['routes'])
    (a.out/'summary.json').write_text(json.dumps(summary, indent=2)+'\n')
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
