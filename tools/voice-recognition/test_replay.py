"""Safety and acoustic-window regressions for the isolated experiments."""
import unittest
from unittest.mock import Mock, patch

import numpy as np

import replay


class RecognitionTest(unittest.TestCase):
    def test_preroll_never_crosses_the_previous_segment_or_reads_unfed_pcm(self):
        audio = np.arange(16000)
        signal = audio[5000:5500]
        extended, start, end = replay.boundary_pcm(audio, signal, 5000, 6100, 4700, 160, 100)
        self.assertEqual((4700, 6100), (start, end))
        np.testing.assert_array_equal(extended, audio[4700:6100])

    def test_start_of_stream_and_zero_context(self):
        audio = np.arange(8000)
        extended, start, end = replay.boundary_pcm(audio, audio[10:500], 10, 8000, 0, 160, 100)
        self.assertEqual((0, 2100), (start, end))
        np.testing.assert_array_equal(extended, audio[:2100])
        baseline, start, end = replay.boundary_pcm(audio, audio[10:500], 10, 8000, 0, 0, 0)
        self.assertEqual((10, 500), (start, end))
        np.testing.assert_array_equal(baseline, audio[10:500])

    def test_normalization_keeps_negation_and_rejects_foreign_tokens(self):
        self.assertEqual("джарвис не сообщения", replay.normalize_asr("Джарвис, не сообщения."))
        self.assertEqual("привет джарвис", replay.normalize_asr("Привет, Джарвис!"))
        self.assertEqual("", replay.normalize_asr("не! Джарвис сообщения."))
        self.assertEqual("", replay.normalize_asr("[шум] Jarvis."))

    def test_greeting_rescue_has_no_inbox_or_single_word_route(self):
        gate = Mock()
        gate.ask.return_value = "none"
        with patch.object(replay, "local_greeting", return_value=True) as rescue:
            for denied in ("джарвис", "джарвисс сообщения", "привет не джарвис", "джарвис сообщения"):
                self.assertEqual("no_candidate", replay.command_result(
                    denied, Mock(), [], gate, {"local_prefix_rescue": True}))
            rescue.assert_not_called()
            self.assertEqual("wake", replay.command_result(
                "привет тебя весь", Mock(), [], gate, {"local_prefix_rescue": True}))
            rescue.assert_called_once()

    def test_single_word_experiment_bypasses_no_private_rule(self):
        gate = Mock()
        with patch.object(replay.base, "decode", return_value="джарвис"):
            self.assertEqual("local_only", replay.command_result("джарвис", Mock(), [], gate, {"single_local": True}))
            self.assertEqual("no_candidate", replay.command_result(
                "джарвис сообщения", Mock(), [], gate, {"single_local": True}))
        gate.ask.assert_not_called()
        with patch.object(replay.base, "decode", return_value="джарвис сообщения"):
            self.assertEqual("rejected", replay.command_result("джарвис", Mock(), [], gate, {"single_local": True}))


if __name__ == "__main__":
    unittest.main()
