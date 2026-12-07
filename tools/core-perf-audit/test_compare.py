import copy
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import compare as audit

HERE = Path(__file__).resolve().parent


class PairAnalysis(unittest.TestCase):
    def setUp(self):
        self.before = audit.load(HERE / "fixtures" / "baseline.json")
        self.after = audit.load(HERE / "fixtures" / "candidate.json")

    def run_pair(self):
        return audit.compare(self.before, self.after)

    def first(self):
        return self.after["windows"][0]

    def test_fixed_synthetic_pair_math(self):
        result = self.run_pair()
        self.assertEqual(result["origin"], "synthetic")
        self.assertEqual(result["summary"]["cpu_one_core_pct"]["median_delta"], -2.5)
        self.assertEqual(result["summary"]["pss_sampled_peak_kib"]["median_delta"], -2000)
        self.assertEqual(result["summary"]["ASR_RESULT"]["median_delta"], -150)
        self.assertEqual(result["summary"]["ASR_DONE"]["paired_windows"], 3)
        self.assertEqual(result["pairs"][0]["metrics"]["ASR_DONE"]["baseline"], 20)

    def test_cpu_can_exceed_one_core_and_pss_can_drop(self):
        w = self.first()
        w["end"]["cpu_ms"] = w["start"]["cpu_ms"] + 240000
        w["end"]["pss_kib"] = w["start"]["pss_kib"] - 1000
        metrics = self.run_pair()["pairs"][0]["metrics"]
        self.assertEqual(metrics["cpu_one_core_pct"]["candidate"], 200)
        self.assertEqual(metrics["pss_change_kib"]["candidate"], -1000)

    def test_missing_counters_and_pss_are_not_zero(self):
        w = self.first()
        w["mid"]["pss_kib"] = None
        del w["end"]["counters"]["ASR_DONE"]
        result = self.run_pair()
        for key in ("pss_sampled_peak_kib", "ASR_DONE"):
            self.assertEqual(result["pairs"][0]["metrics"][key]["status"], "missing")
            self.assertIsNone(result["summary"][key]["median_delta"])

    def test_negative_wrong_type_and_decreased_value_are_invalid(self):
        expected = self.first()["end"]["cpu_ms"]
        for value, error in ((-1, "cpu_ms"), (True, "cpu_ms"), (expected - 24000, "cpu_counter_decreased")):
            self.first()["end"]["cpu_ms"] = value
            with self.subTest(value=value), self.assertRaisesRegex(audit.Invalid, error):
                self.run_pair()
        self.first()["end"]["cpu_ms"] = expected
        counts = self.first()["start"]["counters"]
        counts["ASR_DONE"] = 21
        with self.assertRaisesRegex(audit.Invalid, "event_counter_decreased"):
            self.run_pair()

    def test_diagnostics_reset_preserves_same_process_metrics(self):
        self.first()["end"]["diagnostics_epoch"] += 1
        result = self.run_pair()
        self.assertIn("diagnostics_reset", result["pairs"][0]["issues"])
        self.assertIsNone(result["pairs"][0]["metrics"]["ASR_DONE"]["candidate"])
        self.assertEqual(result["summary"]["cpu_one_core_pct"]["paired_windows"], 3)

    def test_process_restart_is_not_a_negative_sample(self):
        end = self.first()["end"]
        end["process_epoch"] += 1
        end["cpu_ms"] = 0
        result = self.run_pair()
        self.assertIn("process_restarted", result["pairs"][0]["issues"])
        self.assertIsNone(result["pairs"][0]["metrics"]["cpu_one_core_pct"]["delta"])

    def test_no_summary_for_unmatched_pair_or_short_span(self):
        self.after["windows"].pop()
        w = self.first()
        w["end"]["elapsed_ms"] -= 12000
        result = self.run_pair()
        self.assertIn("duration_outside_tolerance", result["pairs"][0]["issues"])
        self.assertEqual(result["pairs"][2]["issues"], ["unmatched_window"])
        self.assertEqual(result["summary"]["cpu_one_core_pct"]["status"], "insufficient_pairs")

    def test_individually_valid_windows_can_differ_too_much(self):
        self.before["windows"][0]["end"]["elapsed_ms"] -= 4000
        self.first()["end"]["elapsed_ms"] += 4000
        result = self.run_pair()
        self.assertEqual(result["pairs"][0]["issues"], ["different_window_durations"])

    def test_thermal_and_order_are_pair_controls(self):
        w = self.first()
        w["order"] = "BA"
        w["start"]["thermal"] = 1
        result = self.run_pair()
        pair = result["pairs"][0]
        self.assertIn("different_order_labels", pair["issues"])
        self.assertIn("different_initial_thermal_status", pair["issues"])
        self.assertEqual(pair["metrics"]["cpu_one_core_pct"]["status"], "descriptive_only")
        w["start"]["thermal"] = None
        self.assertIn("thermal_start_unverified", self.run_pair()["pairs"][0]["issues"])

    def test_known_different_trial_count_blocks_pair(self):
        self.first()["end"]["counters"]["TRIAL_MARKED"] -= 1
        res = self.run_pair()
        self.assertIn("different_marked_trials", res["pairs"][0]["issues"])
        self.assertEqual(res["summary"]["cpu_one_core_pct"]["paired_windows"], 2)

    def test_reject_incompatible_profile_or_origin(self):
        original = copy.deepcopy(self.after)
        for field, value in (("profile", dict(self.after["profile"], power="charging")),
                             ("origin", "device"), ("batch", "f123456789abcdef")):
            self.after = dict(original, **{field: value})
            with self.subTest(field=field), self.assertRaisesRegex(audit.Invalid, "incompatible_profiles"):
                self.run_pair()

    def test_invalid_duplicate_pair_same_build_or_unknown_data(self):
        self.after["build"] = self.before["build"]
        with self.assertRaisesRegex(audit.Invalid, "same_build"):
            self.run_pair()
        self.after["build"] = "b" * 40
        self.after["windows"].append(self.first())
        with self.assertRaisesRegex(audit.Invalid, "duplicate_pair"):
            self.run_pair()
        self.after["windows"].pop()
        self.first()["start"]["transcript"] = "SYNTHETIC"
        with self.assertRaisesRegex(audit.Invalid, "^point$"):
            self.run_pair()

    def test_p95_overflow_and_too_few_samples_are_explicit(self):
        timings = self.first()["timing"]
        timings["ASR_RESULT"] = {"samples": 19, "p95_upper_ms": 800}
        timings["MIC_RETURN"] = {"samples": 20, "p95_upper_ms": -2}
        row = self.run_pair()["pairs"][0]["metrics"]
        self.assertEqual(row["ASR_RESULT"]["status"], "insufficient_timing_samples")
        self.assertEqual(row["ASR_RESULT"]["candidate_samples"], 19)
        self.assertEqual(row["MIC_RETURN"]["status"], "timing_overflow")
        timings["ASR_RESULT"]["p95_upper_ms"] = 799
        with self.assertRaisesRegex(audit.Invalid, "timing_bucket"):
            self.run_pair()

    def test_multiple_pairs_in_one_order_do_not_produce_summary(self):
        for report in (self.before, self.after):
            for w in report["windows"]:
                w["order"] = "AB"
        data = self.run_pair()["summary"]["cpu_one_core_pct"]
        self.assertEqual(data["status"], "insufficient_order_balance")
        self.assertEqual(data["paired_windows"], 3)
        self.assertIsNone(data["median_delta"])

    def test_mid_must_be_in_expected_interval(self):
        self.first()["mid"]["elapsed_ms"] = self.first()["start"]["elapsed_ms"]
        with self.assertRaisesRegex(audit.Invalid, "mid_outside_interval"):
            self.run_pair()

    def test_input_limits_and_numeric_format(self):
        data = [(b'{"x":1,"x":2}', "duplicate_json_key"), (b'{"x":NaN}', "non_integer_json_number"),
                (b'{"x":2.5}', "non_integer_json_number"), (b'{"x":' + b'1' * 5000 + b'}', "integer_too_large"), (b' ' * (audit.MAX_INPUT_BYTES + 1), "input_too_large")]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "numeric.json"
            for raw, message in data:
                path.write_bytes(raw)
                with self.subTest(message=message), self.assertRaisesRegex(audit.Invalid, message):
                    audit.load(path)

    def test_cli_errors_do_not_echo_input_path_or_value(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "not-for-export.json"
            path.write_text('{"str":"not-for-export"}', encoding="utf-8")
            result = subprocess.run([sys.executable, str(HERE / "compare.py"), str(path),
                                     str(HERE / "fixtures" / "candidate.json")],
                                    capture_output=True, text=True, check=False)
        self.assertEqual(result.returncode, 2)
        self.assertNotIn("not-for-export", result.stderr)


if __name__ == "__main__":
    unittest.main()
