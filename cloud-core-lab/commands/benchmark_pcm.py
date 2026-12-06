"""Paired synthetic Linux Vosk benchmark. Synthetic audio and hypotheses stay in memory."""
import argparse
from array import array
from math import sqrt
from pathlib import Path
import random
import re
import subprocess

import vosk

from benchmark_vosk import recog, render

CASES = (
    ("clean", "SMART_INBOX", "джарвис сообщения"),
    ("quiet", "SMART_INBOX", "джарвис сообщение"),
    ("noise", "SMART_INBOX", "джарвис прочитай сообщения"),
    ("noise", "NONE", "джарвис"),
    ("noise", "NONE", "джарвис без сообщений"),
    ("noise", "NONE", "дарвис сообщения"),
)
VOICES = (("ru+m3", 175), ("ru+f2", 145), ("ru+m1", 160))


def vary_signal(pcm, condition, seed):
    if condition == "clean":
        return pcm
    samples = array("h")
    samples.frombytes(pcm)
    rng = random.Random(seed)
    rms = sqrt(sum(sample * sample for sample in samples) / len(samples))
    noise_rms = rms / 10 ** (5 / 20)
    for i, sample in enumerate(samples):
        changed = sample * 0.22 if condition == "quiet" else sample + rng.gauss(0, noise_rms)
        samples[i] = max(-32768, min(32767, round(changed)))
    return samples.tobytes()


def prepare(pcm, java, classes, profile):
    prepared = subprocess.run([java, "-cp", classes, "com.desmond.cloudcore.AudioTransform", profile],
                              input=pcm, stdout=subprocess.PIPE, check=True).stdout
    if profile == "PAD_EDGES":
        if not len(pcm) <= len(prepared) <= 320_000:
            raise ValueError("Edge padding discarded samples or exceeded the clip cap")
    elif len(prepared) != len(pcm):
        raise ValueError("PCM transform changed the sample count")
    return prepared


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("classes")
    parser.add_argument("--java", default="java")
    parser.add_argument("--espeak", default="espeak-ng")
    args = parser.parse_args()
    vosk.SetLogLevel(-1)
    model = vosk.Model(str(args.model))
    for case, (condition, expected, phrase) in enumerate(CASES):
        for index, (voice, speed) in enumerate(VOICES):
            pcm = vary_signal(render(phrase, args.espeak, voice, speed), condition, 611 + 10 * case + index)
            lanes = (
                ("raw", pcm, 0),
                ("gain", prepare(pcm, args.java, args.classes, "NORMALIZE"), 0),
                ("noise_reduction", prepare(pcm, args.java, args.classes, "REDUCE_NOISE"), 0),
                ("edge_padding", prepare(pcm, args.java, args.classes, "PAD_EDGES"), 0),
                ("nbest_top1", pcm, 3),
            )
            for lane, audio, nbest in lanes:
                text, _ = recog(model, audio, max_alternatives=nbest)
                text = re.sub(r"[\r\n\t]", " ", text)
                print("all/" + lane, expected, phrase, text, sep="\t")
                print(condition + "/" + lane, expected, phrase, text, sep="\t")


if __name__ == "__main__":
    main()
