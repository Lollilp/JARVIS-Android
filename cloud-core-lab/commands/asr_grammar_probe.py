"""Streams synthetic Russian references and free Vosk results to the host verifier."""
import argparse
from pathlib import Path
import re

import vosk

from benchmark_vosk import recog, render

CASES = (
    ("agreed", "джарвис покажи новое сообщение"),
    ("agreed", "джарвис покажи новые сообщения"),
    ("mismatch", "джарвис покажи новое сообщения"),
    ("mismatch", "джарвис покажи новые сообщение"),
    ("mismatch", "джарвис прочитай непрочитанное сообщения"),
    ("mismatch", "джарвис посмотри новые сообщение"),
)
VOICES = (("ru+m3", 175), ("ru+f2", 145), ("ru+m1", 160))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("--espeak", default="espeak-ng")
    args = parser.parse_args()
    vosk.SetLogLevel(-1)
    model = vosk.Model(str(args.model))
    for kind, reference in CASES:
        for voice, speed in VOICES:
            pcm = render(reference, args.espeak, voice, speed)
            result, _ = recog(model, pcm)
            print(kind, reference, re.sub(r"[\r\n\t]", " ", result), sep="\t")


if __name__ == "__main__":
    main()
