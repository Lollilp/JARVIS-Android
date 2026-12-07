#!/usr/bin/env python3
"""Compare two host frontends and emit only fixed fixture IDs for the native probe."""
import argparse
import hashlib
import json
import re
import sys
import unicodedata
from importlib.metadata import version
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from core_voice_pack import CONFIG_SHA, sha
from voice_lab import PHRASES

ESPEAK_BRIDGE_SHA = "7ec4a80efda263303c257e77749c18f1d544b5ea3f5102c06b2c4fe2a6323fe6"
ESPEAK_DATA_SHA = "f89f7ad976215c7788c7e6164b8a49584f7b59ded81ab9e3c4ed6f9dae2adedb"
MAX_IDS = 768
CHALLENGES = (
    "Сначала замо́к, потом за́мок.",
    "Ёж и ёлка. Съешь ещё этих мягких булок.",
    "До старта 03:07. Осталось 2,5 минуты.",
    "Сегодня 7 декабря 2026 года.",
    "Питание: 21 процент, напряжение 5,2 вольта.",
    "Файл ZIP, Bluetooth, Wi-Fi и USB-C.",
    "Версия 1.27.0, API, ARM64.",
    "Подключи Wi-Fi: время проверки, Wi-Fi.",
    "Пауза; повтор. Готово?",
    "[[aɪ aʊ ɔɪ eɪ oʊ]].",
)


def tree_sha(root):
    digest = hashlib.sha256()
    for path in sorted(p for p in root.rglob("*") if p.is_file()):
        digest.update(path.relative_to(root).as_posix().encode() + b"\0" + bytes.fromhex(sha(path)))
    return digest.hexdigest()


def group_codepoints(text, clusters):
    symbols = unicodedata.normalize("NFD", text)
    lengths = sorted({len(item) for item in clusters}, reverse=True)
    at = 0
    while at < len(symbols):
        part = next((symbols[at:at + length] for length in lengths
                     if symbols[at:at + length] in clusters), symbols[at])
        yield part
        at += len(part)


def natural_phonemes(clauses, clusters):
    current, sentences = [], []
    for phones, separator, ended in clauses:
        stripped = re.sub(r"\([^)]+\)", "", phones)
        current.append(stripped + separator + (" " if separator in (",", ":", ";") else ""))
        if ended:
            sentences.append(list(group_codepoints("".join(current), clusters)))
            current.clear()
    if current and "".join(current):
        sentences.append(list(group_codepoints("".join(current), clusters)))
    return sentences


def frontend(text, clauses_for, clusters):
    blocks = re.split(r"(\[\[.*?\]\])", text)
    sentences = []
    previous_raw = False
    for index, block in enumerate(blocks):
        if block.startswith("[["):
            if not sentences:
                sentences.append([])
            if index and blocks[index - 1].endswith(" "):
                sentences[-1].append(" ")
            # Piper treats explicit IPA blocks as codepoints, bypassing eSpeak and cluster merging.
            sentences[-1].extend(block[2:-2].strip())
            if index + 1 < len(blocks) and blocks[index + 1].startswith(" "):
                sentences[-1].append(" ")
            previous_raw = True
        else:
            batch = natural_phonemes(clauses_for(block), clusters)
            if previous_raw and batch:
                sentences[-1].extend(batch.pop(0))
            sentences.extend(batch)
            previous_raw = False
    if sentences and not sentences[-1]:
        sentences.pop()
    return sentences


def model_ids(phonemes, table):
    ids = [*table["^"], *table["_"]]
    for phoneme in phonemes:
        if phoneme not in table:
            raise ValueError("unmapped phoneme in fixed challenge")
        ids.extend(table[phoneme])
        ids.extend(table["_"])
    ids.extend(table["$"])
    return ids


def collect(config_path):
    if sha(config_path) != CONFIG_SHA or version("piper-tts") != "1.8.0":
        raise ValueError("wrong model config or Piper version")
    from piper import PiperVoice, espeakbridge
    from piper.config import PiperConfig
    from piper.voice import ESPEAK_DATA_DIR

    front_hash = tree_sha(ESPEAK_DATA_DIR)
    if front_hash != ESPEAK_DATA_SHA or sha(Path(espeakbridge.__file__)) != ESPEAK_BRIDGE_SHA:
        raise ValueError("use the pinned Linux x86_64 Piper bridge and data")
    config = json.loads(config_path.read_text())
    table = config["phoneme_id_map"]
    clusters = {"".join(item) for item in config["vowel_clusters"]}
    if len(table) != 166 or not clusters <= table.keys():
        raise ValueError("incomplete configuration")
    # Only the reference wrapper is reused. The candidate reads the same pinned native clauses.
    voice = PiperVoice(session=None, config=PiperConfig.from_dict(config), use_tashkeel=False)
    espeakbridge.initialize(str(ESPEAK_DATA_DIR))

    def clauses(text):
        espeakbridge.set_voice(config["espeak"]["voice"])
        return espeakbridge.get_phonemes(text)

    fixtures = []
    observed_clusters = set()
    for case, phrase in enumerate(PHRASES + CHALLENGES, 1):
        if len(phrase) > 240:
            raise ValueError("phrase limit")
        reference = voice.phonemize(phrase)
        candidate = frontend(phrase, clauses, clusters)
        original_ids = [voice.phonemes_to_ids(sentence) for sentence in reference]
        wrapped_ids = [model_ids(sentence, table) for sentence in candidate]
        if candidate != reference or wrapped_ids != original_ids:
            raise ValueError(f"frontend parity failed in fixture {case}")
        if not original_ids or any(not 0 < len(row) <= MAX_IDS or
                                   any(not 0 <= token < config["num_symbols"] for token in row)
                                   for row in original_ids):
            raise ValueError("fixture IDs outside bounds")
        fixtures.append(original_ids)
        observed_clusters.update(token for sentence in candidate for token in sentence if token in clusters)

    # Exhaustive check of the table, including the five multi-symbol IPA entries.
    for token in table:
        if model_ids([token], table) != voice.phonemes_to_ids([token]):
            raise ValueError("table parity failure")
    nfd = list(group_codepoints("ã", clusters))
    if nfd != ["a", "\u0303"] or model_ids(nfd, table) != voice.phonemes_to_ids(nfd):
        raise ValueError("NFD parity failure")
    if not observed_clusters:
        raise ValueError("corpus must exercise eSpeak cluster joining")
    return fixtures, dict(phrases=len(fixtures), sentences=sum(map(len, fixtures)),
                          table_entries=len(table), multi_symbol_entries=len(clusters),
                          natural_clusters_exercised=len(observed_clusters), espeak_data_sha256=front_hash)


def emit_header(fixtures):
    lines = ["#pragma once", "inline constexpr Fixture kFixtures[] = {"]
    defs = []
    for index, sentences in enumerate(fixtures):
        segments = []
        for offset, values in enumerate(sentences):
            name = f"ids_{index}_{offset}"
            defs.append(f"inline constexpr int64_t {name}[] = {{" + ", ".join(map(str, values)) + "};")
            segments.append(f"{{{name}, {len(values)}}}")
        name = f"segments_{index}"
        defs.append(f"inline constexpr Segment {name}[] = {{" + ", ".join(segments) + "};")
        lines.append(f"    {{{name}, {len(segments)}}},")
    return "\n".join([lines[0], *defs, *lines[1:], "};", ""])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--header", required=True, type=Path)
    args = parser.parse_args()
    fixtures, result = collect(args.config)
    data = emit_header(fixtures).encode()
    args.header.write_bytes(data)
    print(json.dumps({**result, "header_sha256": hashlib.sha256(data).hexdigest()}))


if __name__ == "__main__":
    main()
