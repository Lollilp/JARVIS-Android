"""Tests for the replay rules, with no hard-coded transcripts or Android access."""
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_native_russian as runner


class ReplayTest(unittest.TestCase):
    def test_android_padding_and_pcm_rounding(self):
        result = runner.clip_pcm(np.array([-1.0, 0.5 / 32768, 1.0], dtype=np.float32))
        self.assertEqual(16003, len(result))
        self.assertEqual([-32768, 1, 32767], result[4000:4003].tolist())
        self.assertTrue(np.all(result[:4000] == 0) and np.all(result[4003:] == 0))

    def test_too_long_segment_does_not_call_vosk_or_gate(self):
        vad = Mock()
        vad.empty.side_effect = [False, True, True]
        vad.front = SimpleNamespace(start=0, samples=np.zeros(126400, dtype=np.float32))
        model, gate = Mock(), Mock()
        results, _ = runner.replay(vad, model, gate, np.zeros(1280), 0, False)
        self.assertEqual(["long"], [s["outcome"] for s in results])
        self.assertEqual([], model.mock_calls)
        self.assertEqual([], gate.mock_calls)

    def test_quarantine_discards_continuous_speech_even_if_native_segment_is_shorter(self):
        class LongVad:
            frame = 0
            queued = False
            front = SimpleNamespace(start=0, samples=np.zeros(125000, dtype=np.float32))

            def reset(self):
                self.frame = 0
                self.queued = False

            def accept_waveform(self, window):
                self.frame += 1
                if self.frame == 250:
                    self.queued = True

            def is_speech_detected(self):
                return self.frame < 250

            def empty(self):
                return not self.queued

            def pop(self):
                self.queued = False

        model, gate = Mock(), Mock()
        results, _ = runner.replay(LongVad(), model, gate, np.zeros(132000), 0, True)
        self.assertEqual(["quarantined"], [s["outcome"] for s in results])
        self.assertEqual([], model.mock_calls)
        self.assertEqual([], gate.mock_calls)

    def test_negative_hours_go_to_the_denominator_not_true_positives(self):
        summary = runner.summarize([
            dict(expected="wake", actions=["wake", "wake"], samples=16000, segments=[], vad_compute_wall_ms=2),
            dict(expected="none", actions=["inbox"], samples=32000, segments=[], vad_compute_wall_ms=3),
        ], 1, 2, 1024)
        self.assertEqual({}, summary["successes"])
        self.assertEqual({"inbox": 1}, summary["false_positive_actions"])
        self.assertEqual(2.0, summary["negative_pcm_seconds"])
        self.assertIsNone(summary["free_empty_rate"])


if __name__ == "__main__":
    unittest.main()
