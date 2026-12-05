"""Generate two synthetic voices in memory and run independent Linux Vosk comparisons."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import sys

import vosk


def render(text, tts, voice, speed):
    if not text:
        return bytes(2 * 16_000)
    wav = subprocess.run([tts, "--stdout", "-v", voice, "-s", str(speed), text],
                         check=True, stdout=subprocess.PIPE).stdout
    return subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-i", "pipe:0",
                           "-ar", "16000", "-ac", "1", "-f", "s16le", "pipe:1"],
                          input=wav, check=True, stdout=subprocess.PIPE).stdout


def recog(model, pcm, grammar=None, max_alternatives=0):
    engine = (vosk.KaldiRecognizer(model, 16000) if grammar is None
              else vosk.KaldiRecognizer(model, 16000, grammar))
    if max_alternatives:
        engine.SetMaxAlternatives(max_alternatives)
    chunks = []
    for offset in range(0, len(pcm), 8000):
        if engine.AcceptWaveform(pcm[offset:offset + 8000]):
            chunks.append(json.loads(engine.Result()))
    chunks.append(json.loads(engine.FinalResult()))
    one_best = []
    alternatives = 0
    for result in chunks:
        choices = result.get("alternatives", [])
        alternatives += max(0, len(choices) - 1)
        one_best.append((choices[0] if choices else result).get("text", ""))
    return " ".join(word for word in one_best if word), alternatives


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("library", type=Path)
    parser.add_argument("--espeak", default="espeak-ng")
    args = parser.parse_args()
    library = json.loads(args.library.read_text(encoding="utf-8"))
    grammar = sorted({"джарвис " + word for command in library["commands"] for word in command["strict"]})
    grammar.append("[unk]")
    grammar_json = json.dumps(grammar, ensure_ascii=False)
    vosk.SetLogLevel(0)
    model = vosk.Model(str(args.model))
    vosk.SetLogLevel(-1)
    cases = Path(__file__).with_name("holdout")
    total, additional, with_alternatives, changed = 0, 0, 0, 0
    max_clip_samples = 160_000
    for split in ("positive", "negative"):
        for line in cases.joinpath(f"{split}.tsv").read_text(encoding="utf-8").splitlines():
            expected, reference = line.split("\t", 1)
            if reference == "<silence>":
                reference = ""
            for voice, speed in (("ru+m3", 175), ("ru+f2", 135)):
                pcm = render(reference, args.espeak, voice, speed)
                if not pcm or len(pcm) > max_clip_samples * 2:
                    raise ValueError("Synthetic clip does not fit the Android duration limit")
                free, _ = recog(model, pcm)
                constrained, _ = recog(model, pcm, grammar_json)
                nbest, count = recog(model, pcm, max_alternatives=3)
                total += 1
                changed += free != nbest
                additional += count
                with_alternatives += count > 0
                for name, text in (("free", free), ("dynamic", constrained), ("nbest_top1", nbest)):
                    print(name, expected, reference, re.sub(r"[\r\n\t]", " ", text), sep="\t")
    vosk.SetLogLevel(0)
    # Ask Kaldi to report unknown words for this same grammar, then discard the recognizer.
    vosk.KaldiRecognizer(model, 16000, grammar_json)
    print(f"Clips {total}, additional hypotheses {additional}, clips with alternatives {with_alternatives}, "
          f"changed top-1 {changed}", file=sys.stderr)


if __name__ == "__main__":
    main()
