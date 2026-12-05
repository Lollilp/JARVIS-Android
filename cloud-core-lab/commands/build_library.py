"""Compile the repository's small author-maintained Russian morphology dictionary into the APK asset."""
import argparse
import itertools
import json
from pathlib import Path
import re
from string import Formatter

WORD = re.compile(r"[а-яё]+")
ID = re.compile(r"[A-Z][A-Z0-9_]{1,39}")
NOUN_FORM = re.compile(r"(nom|gen|dat|acc|ins|prep)_(sg|pl)")
GENDERS = {"masculine", "feminine", "neuter"}
BLOCKED = {"джарвис", "не", "ни", "нет", "без", "нельзя", "никаких", "никогда", "и", "или", "либо"}
CATEGORIES = ("strict", "synonyms", "alternatives", "phonetic")
SEMANTIC_ACTIONS = {"открой", "отобрази", "покажи", "проверь", "прочитай", "сообщи", "уточни", "скажи", "глянь", "подскажи"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_phrase(phrase):
    words = phrase.split(" ")
    require(1 <= len(words) <= 5 and all(WORD.fullmatch(word) and word not in BLOCKED for word in words),
            "Invalid command phrase")


def agreeing_form(adjective, head, noun_form, dictionary):
    parsed = NOUN_FORM.fullmatch(noun_form)
    require(parsed is not None, "Invalid head case and number")
    case, number = parsed.groups()
    noun = dictionary["agreement"]["nouns"][head]
    gender = noun["gender"]
    animate = noun["animate"]
    require(gender in GENDERS and type(animate) is bool, "Invalid noun agreement features")
    key = f"{case}_{number}" + (f"_{gender}" if number == "sg" else "")
    if case == "acc" and (number == "pl" or gender == "masculine"):
        key += "_animate" if animate else "_inanimate"
    return dictionary["agreement"]["adjectives"][adjective][key]


def expand(rule, dictionary, mismatches=None):
    slots = rule["slots"]
    template = rule["template"]
    placeholders = [(field, spec, conv) for _, field, spec, conv in Formatter().parse(template) if field is not None]
    fields = [field for field, _, _ in placeholders]
    require(0 < len(fields) <= 5 and len(fields) == len(slots) and set(fields) == set(slots)
            and all(not spec and not conv for _, spec, conv in placeholders), "Invalid morphology template")
    heads = {}
    dependents = {}
    for field in fields:
        entry = slots[field]
        if set(entry) == {"lemma", "forms"}:
            tags = entry["forms"]
            require(0 < len(tags) <= 8 and all(NOUN_FORM.fullmatch(tag) for tag in tags),
                    "Invalid noun morphology selection")
            heads[field] = tags
        elif set(entry) == {"adjective", "agreeWith"}:
            dependents[field] = entry
        else:
            raise ValueError("Invalid morphology slot")
    require(0 < len(heads) <= 3 and all(entry["agreeWith"] in heads for entry in dependents.values()),
            "Agreement must refer to a noun slot")

    expansions = []
    for selection in itertools.product(*heads.values()):
        tags = dict(zip(heads, selection, strict=True))
        words = {field: dictionary["lexemes"][slots[field]["lemma"]][tag] for field, tag in tags.items()}
        for field, entry in dependents.items():
            head = entry["agreeWith"]
            words[field] = agreeing_form(entry["adjective"], slots[head]["lemma"], tags[head], dictionary)
        expansions.append(template.format(**words))
        if mismatches is not None:
            for field, entry in dependents.items():
                forms = dictionary["agreement"]["adjectives"][entry["adjective"]].values()
                for wrong_form in set(forms) - {words[field]}:
                    mismatches.add(template.format(**{**words, field: wrong_form}))
    return expansions


def compile_library(source, dictionary):
    require(source["schemaVersion"] == dictionary["schemaVersion"] == 1, "Unsupported input schema")
    version = source["libraryVersion"]
    require(type(version) is int and version > 0, "Invalid library version")
    seen = set()
    commands = []
    agreement = set() if source.get("emitAgreementDiagnostics") is True else None
    for item in source["commands"]:
        identifier = item["id"]
        require(ID.fullmatch(identifier) and identifier not in seen and identifier != "NONE", "Invalid command ID")
        seen.add(identifier)
        groups = {category: sorted(set(item[category])) for category in CATEGORIES}
        groups["morphology"] = sorted({phrase for rule in item["morphology"]
                                      for phrase in expand(rule, dictionary, agreement)})
        groups["fuzzy"] = sorted(set(item["fuzzy"]))
        require(groups["strict"], "Missing strict phrases")
        for phrases in groups.values():
            for phrase in phrases:
                validate_phrase(phrase)
        require(set(groups["fuzzy"]) <= set(groups["strict"] + groups["synonyms"] + groups["alternatives"]
                                            + groups["morphology"]), "Fuzzy targets must be declared non-phonetic phrases")
        commands.append({"id": identifier, **groups})
    require(0 < len(commands) <= 32, "Invalid command count")
    require(sum(len(item[group]) for item in commands for group in (*CATEGORIES, "morphology")) <= 512,
            "Compiled library exceeds Android phrase limit")
    compiled = {"schemaVersion": 1, "libraryVersion": version, "commands": sorted(commands, key=lambda item: item["id"])}
    allowed = {phrase for item in commands for group in (*CATEGORIES, "morphology") for phrase in item[group]}
    frames = []
    declarations = [(frame, False) for frame in source.get("semanticFrames", ())]
    for group in source.get("clarificationFrames", ()):
        intents = group["intents"]
        require(2 <= len(intents) <= 4 and len(set(intents)) == len(intents),
                "Clarification requires distinct choices")
        declarations.extend(({"id": intent, "actions": group["actions"], "objects": group["objects"]}, True)
                            for intent in intents)
    for frame, clarification in declarations:
        require(frame["id"] in seen, "Semantic frames must refer to a declared intent")
        actions = sorted(set(frame["actions"]))
        require(0 < len(actions) and set(actions) <= SEMANTIC_ACTIONS, "Unsupported semantic action")
        objects, wrong_objects = set(), set()
        for item in frame["objects"]:
            if isinstance(item, str):
                objects.add(item)
            else:
                objects.update(expand(item, dictionary, wrong_objects if agreement is not None and not clarification else None))
        require(0 < len(objects) <= 64, "Invalid semantic object count")
        for action, obj in itertools.product(actions, objects):
            phrase = f"{action} {obj}"
            validate_phrase(phrase)
            allowed.add(phrase)
        if agreement is not None:
            agreement.update(f"{action} {obj}" for action, obj in itertools.product(actions, wrong_objects))
        frames.append({"id": frame["id"], "actions": actions, "objects": sorted(objects)})
    if frames:
        require(len(frames) <= 16, "Too many semantic frames")
        compiled["semanticFrames"] = sorted(frames, key=lambda frame: (frame["id"], frame["actions"], frame["objects"]))
    if agreement is not None:
        rejected = sorted(agreement - allowed)
        require(len(rejected) <= 512, "Too many agreement diagnostics")
        for phrase in rejected:
            validate_phrase(phrase)
        compiled["agreementMismatches"] = rejected
    return compiled


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("dictionary", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    read = lambda path: json.loads(path.read_text(encoding="utf-8"))
    compiled = compile_library(read(args.source), read(args.dictionary))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(compiled, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
