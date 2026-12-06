import argparse
import collections
import json
import re
from pathlib import Path
import subprocess
import sys

import numpy as np
import vosk
from piper import PiperVoice

sys.path.insert(0, str(Path.cwd() / "tools"))
import test_native_russian as runner
from generate_russian_fixtures import render, silence

parser = argparse.ArgumentParser(description="Compare Beta 6.0 and 6.1 on synthetic Russian PCM")
parser.add_argument("--corpus", type=Path, required=True)
parser.add_argument("--vad", type=Path, required=True)
parser.add_argument("--vosk-model", type=Path, required=True)
parser.add_argument("--piper-voice", type=Path, required=True)
args = parser.parse_args()
ROOT = args.corpus
SOURCE = "app/src/main/java/com/desmond/gptwake/RussianWakeGate.java"
OLD = subprocess.check_output(["git", "show", f"9720b282dbd3bc87a659acb1efbfdfe3fcb91154:{SOURCE}"], text=True)
NEW = Path(SOURCE).read_text()
ENGINE = Path(SOURCE).with_name("RussianWakeEngine.java").read_text()
DATE = "джарвис какая сегодня дата"
WAKE = "привет джарвис"

def grammar(source):
    strings = dict(re.findall(r'static final String (\w+) = "([^"]+)";', source))
    array = re.search(r'DEVICE = \{([^}]+)', source).group(1).split(",")
    local = [strings[key.strip()] for key in array]
    prefix = re.search(r'PHRASES = \{([\s\S]+?)\};', ENGINE).group(1)
    for name in re.findall(r'RussianWakeGate\.(\w+)', prefix):
        local.append(strings[name])
    local.extend(re.findall(r'"([^"]+)"', prefix))
    local.extend(re.findall(r'"([^"]+)"', re.search(r'GPT_PHRASES = \{([\s\S]+?)\};', source).group(1)))
    return local

class Gate:
    def __init__(self, source):
        self.grammar = grammar(source)
        self.telegram = self.grammar
    def ask(self, mode, free, restricted=None):
        accepted = set(self.grammar) & {DATE, WAKE}
        if mode == "candidate":
            return "built-in" if free in accepted else "none"
        return ("date" if free == DATE else "wake") if free in accepted and free == restricted else "none"

vosk.SetLogLevel(-1)
model = vosk.Model(str(args.vosk_model))
vad = runner.vad_model(args.vad, 450)
cases = []
manifest = json.loads((ROOT / "manifest.json").read_text())
for case in manifest["splits"]["holdout"]:
    if case["expected"] in ("wake", "none"):
        cases.append((case["kind"], case["expected"], runner.read_fixture(ROOT, case), case["speech_end_sample"]))

weights = args.piper_voice
voice = PiperVoice.load(weights, config_path=weights.with_suffix(".onnx.json"))
for phrase, expected in [(DATE, "date"), ("дарвис какая сегодня дата", "none"),
                         ("джарвис не говори какая сегодня дата", "none"),
                         ("джарвис какая сегодня дата и сообщения", "none")]:
    for speed in (0.9, 1.1, 1.35):
        body = render(voice, phrase, speed)
        cases.append(("new-date" if expected == "date" else "date-negative", expected,
                      np.concatenate((silence(480), body, silence(1600))), len(body) + 7680))

for version, source in [("6.0", OLD), ("6.1", NEW)]:
    gate = Gate(source)
    counts = collections.Counter()
    for group, expected, samples, edge in cases:
        rows, _ = runner.replay(vad, model, gate, samples, edge, False)
        actual = [r["outcome"] for r in rows if r["outcome"] in ("wake", "date")]
        if group == "new-date":
            key = "date"
        elif expected == "none":
            key = "negative"
        else:
            key = "wake/" + group
        counts[key + "/total"] += 1
        counts[key + "/success"] += actual == ([expected] if expected != "none" else [])
        counts[key + "/multi_vad"] += len(rows) > 1
        counts[key + "/empty_free"] += sum(r["outcome"] == "free_empty" for r in rows)
        counts[key + "/no_candidate"] += sum(r["outcome"] == "no_candidate" for r in rows)
    print(version, json.dumps(counts, sort_keys=True), flush=True)
