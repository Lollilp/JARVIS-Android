import copy
from hashlib import sha256
import json
from pathlib import Path
import struct
import unittest

from build_library import compile_library, expand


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
        with self.assertRaises(ValueError):
            compile_library(self.source, self.dictionary)

    def test_public_update_contains_the_reproducible_compiler_output(self):
        updates = Path(__file__).parent / "updates"
        for version, artifact in ((4, "library-v4.jarlib"), (5, "library-v5.jarlib"), (6, "library-v6.jarlib"), (7, "latest.jarlib")):
            with self.subTest(version=version):
                source = json.loads((updates / f"library-v{version}.source.json").read_text(encoding="utf-8"))
                compiled = compile_library(source, self.dictionary)
                expected = (json.dumps(compiled, ensure_ascii=False, indent=2) + "\n").encode()
                envelope = (updates / artifact).read_bytes()
                domain = b"JARVIS-LANGUAGE-LIBRARY-V2"
                header_end = len(domain) + 20
                self.assertTrue(envelope.startswith(domain))
                self.assertEqual((1, 1, 1, version, len(expected)), struct.unpack(">5i", envelope[len(domain):header_end]))
                self.assertEqual(sha256(expected).digest(), envelope[header_end:header_end + 32])
                self.assertEqual(expected, envelope[header_end + 32 + 64:])

    def test_v5_generates_only_agreed_inbox_pairs_and_retains_each_v4_intent(self):
        updates = Path(__file__).parent / "updates"
        releases = [{item["id"]: item for item in compile_library(
            json.loads((updates / f"library-v{version}.source.json").read_text(encoding="utf-8")),
            self.dictionary)["commands"]} for version in (4, 5)]
        before, after = releases
        self.assertEqual(before.keys(), after.keys())
        groups = ("strict", "morphology", "synonyms", "alternatives", "phonetic")
        for command, item in before.items():
            self.assertEqual(item["strict"], after[command]["strict"])
            self.assertTrue({phrase for group in groups for phrase in item[group]}
                            <= {phrase for group in groups for phrase in after[command][group]})
        self.assertEqual({"покажи новое сообщение", "покажи новые сообщения"},
                         {p for p in after["SMART_INBOX"]["morphology"] if p.startswith("покажи нов")})
        self.assertIn("скажи текущее время", after["SHOW_TIME"]["morphology"])
        self.assertIn("подскажи текущую дату", after["SHOW_DATE"]["morphology"])
        self.assertIn("покажи текущий заряд батареи", after["BATTERY_STATUS"]["morphology"])

    def test_gender_case_number_and_animacy_are_inherited_from_the_noun(self):
        dialect = copy.deepcopy(self.dictionary)
        dialect["lexemes"]["сотрудник"] = {"acc_sg": "сотрудника", "acc_pl": "сотрудников"}
        dialect["agreement"]["nouns"]["сотрудник"] = {"gender": "masculine", "animate": True}
        dialect["agreement"]["adjectives"]["новый"].update({
            "acc_sg_masculine_animate": "нового", "acc_pl_animate": "новых"})
        rule = {"template": "покажи {a} {n}", "slots": {
            "a": {"adjective": "новый", "agreeWith": "n"},
            "n": {"lemma": "сотрудник", "forms": ["acc_sg", "acc_pl"]},
        }}
        self.assertEqual(["покажи нового сотрудника", "покажи новых сотрудников"], expand(rule, dialect))
        rule["slots"]["a"]["agreeWith"] = "a"
        with self.assertRaises(ValueError):
            expand(rule, dialect)

    def test_v6_preserves_routes_and_binds_semantic_object_agreement(self):
        updates = Path(__file__).parent / "updates"
        v5, v6 = [compile_library(json.loads((updates / f"library-v{version}.source.json")
             .read_text(encoding="utf-8")), self.dictionary) for version in (5, 6)]
        self.assertEqual(v5["commands"], v6["commands"])
        wrong = set(v6["agreementMismatches"])
        self.assertIn("покажи новое сообщения", wrong)
        self.assertIn("открой новые сообщение", wrong)
        self.assertNotIn("покажи новое сообщение", wrong)
        inbox = next(frame for frame in v6["semanticFrames"] if frame["id"] == "SMART_INBOX")
        self.assertIn("новое сообщение", inbox["objects"])
        self.assertIn("новые сообщения", inbox["objects"])
        self.assertNotIn("новое сообщения", inbox["objects"])

    def test_v7_adds_only_bounded_clarification_frames(self):
        updates = Path(__file__).parent / "updates"
        source_v6, source_v7 = [json.loads((updates / f"library-v{version}.source.json").read_text(encoding="utf-8"))
                               for version in (6, 7)]
        v6, v7 = [compile_library(source, self.dictionary) for source in (source_v6, source_v7)]
        self.assertEqual(v6["commands"], v7["commands"])
        self.assertEqual(v6["agreementMismatches"], v7["agreementMismatches"])
        self.assertTrue(all(frame in v7["semanticFrames"] for frame in v6["semanticFrames"]))
        added = [frame for frame in v7["semanticFrames"] if frame not in v6["semanticFrames"]]
        self.assertEqual(4, len(added))
        date_frames = [frame for frame in added if "актуальную информацию" in frame["objects"]]
        self.assertEqual({"SHOW_TIME", "SHOW_DATE"}, {frame["id"] for frame in date_frames})
        self.assertTrue(all("актуальные информацию" not in frame["objects"] for frame in added))
        for invalid in (["SHOW_TIME"], ["SHOW_TIME", "SHOW_TIME"], ["SHOW_TIME", "UNKNOWN_ACTION"]):
            modified = copy.deepcopy(source_v7)
            modified["clarificationFrames"][0]["intents"] = invalid
            with self.assertRaises(ValueError):
                compile_library(modified, self.dictionary)

    def test_compiler_rejects_semantic_action_outside_read_only_vocabulary(self):
        unsafe = copy.deepcopy(self.source)
        unsafe["semanticFrames"] = [{"id": "SMART_INBOX", "actions": ["удали"], "objects": ["сообщения"]}]
        with self.assertRaises(ValueError):
            compile_library(unsafe, self.dictionary)
