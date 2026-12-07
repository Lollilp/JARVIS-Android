import hashlib
import os
import unittest
from pathlib import Path

from fixtures import collect, emit_header, frontend, group_codepoints, model_ids, natural_phonemes


class PhonemeParity(unittest.TestCase):
    def test_nfd_and_longest_cluster(self):
        self.assertEqual(["a", "\u0303", "aɪ", "ʊ"], list(group_codepoints("ãaɪʊ", {"aɪ", "ɪʊ"})))

    def test_punctuation_and_native_language_markers(self):
        clauses = [("(en)waɪ(ru)", ",", False), ("faɪ", "!", True)]
        self.assertEqual([["w", "aɪ", ",", " ", "f", "aɪ", "!"]], natural_phonemes(clauses, {"aɪ"}))

    def test_explicit_ipa_bypasses_clusters(self):
        self.assertEqual([["a", "ɪ"]], frontend("[[aɪ]]", lambda _: [], {"aɪ"}))

    def test_padding_bos_eos_and_all_ids(self):
        table = {"^": [1], "$": [2], "_": [0], "aɪ": [161, 202], "a": [14]}
        self.assertEqual([1, 0, 161, 202, 0, 14, 0, 2], model_ids(["aɪ", "a"], table))
        with self.assertRaisesRegex(ValueError, "unmapped"):
            model_ids(["unknown"], table)

    @unittest.skipUnless(os.environ.get("DENIS_CONFIG"), "set DENIS_CONFIG to verify the pinned Piper corpus")
    def test_full_reference_and_reproducible_native_ids(self):
        vectors, summary = collect(Path(os.environ["DENIS_CONFIG"]))
        self.assertEqual((22, 31, 166, 5, 2), tuple(summary[key] for key in (
            "phrases", "sentences", "table_entries", "multi_symbol_entries", "natural_clusters_exercised")))
        self.assertEqual("04be2e17c4ed67e72c18c075bde8eba20afd44d26994d656800035c4cd358700",
                         hashlib.sha256(emit_header(vectors).encode()).hexdigest())
