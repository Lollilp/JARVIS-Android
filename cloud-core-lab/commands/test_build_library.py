import copy
import json
from pathlib import Path
import unittest

from build_library import compile_library


class CommandLibraryCompilerTest(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).parent
        self.source = json.loads((root / "library.json").read_text(encoding="utf-8"))
        self.dictionary = json.loads((root / "ru-morphology.json").read_text(encoding="utf-8"))

    def test_dictionary_expansion_preserves_named_grammatical_cases(self):
        commands = {item["id"]: item for item in compile_library(self.source, self.dictionary)["commands"]}
        self.assertEqual(commands["SMART_INBOX"]["morphology"], ["покажи сообщение", "покажи сообщения", "прочитай сообщение", "прочитай сообщения"])
        self.assertEqual(commands["SHOW_TIME"]["morphology"], ["сколько времени"])

    def test_output_is_deterministic(self):
        other = copy.deepcopy(self.source)
        other["commands"].reverse()
        for command in other["commands"]:
            command["strict"].reverse()
        self.assertEqual(compile_library(self.source, self.dictionary), compile_library(other, self.dictionary))

    def test_rejects_commands_with_negation_name_or_conflicting_conjunction(self):
        for phrase in ("джарвис сообщения", "без сообщений", "сообщения или время", "сообщения?"):
            with self.subTest(phrase=phrase):
                source = copy.deepcopy(self.source)
                source["commands"][0]["synonyms"].append(phrase)
                with self.assertRaises(ValueError):
                    compile_library(source, self.dictionary)

    def test_rejects_undeclared_fuzzy_targets_and_unknown_morphology_tags(self):
        source = copy.deepcopy(self.source)
        source["commands"][0]["fuzzy"].append("совещание")
        with self.assertRaises(ValueError):
            compile_library(source, self.dictionary)
        self.source["commands"][0]["morphology"][0]["slots"]["inbox"]["forms"].append("unknown")
        with self.assertRaises(KeyError):
            compile_library(self.source, self.dictionary)
