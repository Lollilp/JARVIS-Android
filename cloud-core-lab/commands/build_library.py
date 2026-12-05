"""Compile the repository's small author-maintained Russian morphology dictionary into the APK asset."""
import argparse
import itertools
import json
from pathlib import Path
import re
from string import Formatter

WORD = re.compile(r"[а-яё]+")
ID = re.compile(r"[A-Z][A-Z0-9_]{1,39}")
BLOCKED = {"джарвис", "не", "ни", "нет", "без", "нельзя", "никаких", "никогда", "и", "или", "либо"}
CATEGORIES = ("strict", "synonyms", "alternatives", "phonetic")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_phrase(phrase):
    words = phrase.split(" ")
    require(1 <= len(words) <= 5 and all(WORD.fullmatch(word) and word not in BLOCKED for word in words),
            "Invalid command phrase")


def expand(rule, lexemes):
    slots = rule["slots"]
    template = rule["template"]
    fields = [field for _, field, spec, conv in Formatter().parse(template)
              if field is not None and not spec and not conv]
    require(fields and len(fields) == len(slots) and set(fields) == set(slots), "Invalid morphology template")
    forms = []
    for field in fields:
        entry = slots[field]
        paradigm = lexemes[entry["lemma"]]
        require(entry["forms"], "Empty morphology selection")
        forms.append([paradigm[tag] for tag in entry["forms"]])
    require(len(fields) <= 3 and all(len(choices) <= 8 for choices in forms), "Morphology expansion is too large")
    return [template.format(**dict(zip(fields, values, strict=True))) for values in itertools.product(*forms)]


def compile_library(source, dictionary):
    require(source["schemaVersion"] == dictionary["schemaVersion"] == 1, "Unsupported input schema")
    version = source["libraryVersion"]
    require(type(version) is int and version > 0, "Invalid library version")
    seen = set()
    commands = []
    for item in source["commands"]:
        identifier = item["id"]
        require(ID.fullmatch(identifier) and identifier not in seen and identifier != "NONE", "Invalid command ID")
        seen.add(identifier)
        groups = {category: sorted(set(item[category])) for category in CATEGORIES}
        groups["morphology"] = sorted({phrase for rule in item["morphology"]
                                      for phrase in expand(rule, dictionary["lexemes"])})
        groups["fuzzy"] = sorted(set(item["fuzzy"]))
        require(groups["strict"], "Missing strict phrases")
        for phrases in groups.values():
            for phrase in phrases:
                validate_phrase(phrase)
        require(set(groups["fuzzy"]) <= set(groups["strict"] + groups["synonyms"] + groups["alternatives"]
                                            + groups["morphology"]), "Fuzzy targets must be declared non-phonetic phrases")
        commands.append({"id": identifier, **groups})
    require(0 < len(commands) <= 32, "Invalid command count")
    return {"schemaVersion": 1, "libraryVersion": version, "commands": sorted(commands, key=lambda item: item["id"])}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("dictionary", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    read = lambda path: json.loads(path.read_text(encoding="utf-8"))
    compiled = compile_library(read(args.source), read(args.dictionary))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(compiled, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
