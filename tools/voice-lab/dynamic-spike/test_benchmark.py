import tempfile
import time
import unittest
from pathlib import Path

import numpy as np

from benchmark import MAX_MODEL_BYTES, RATE, SpikeError, Worker, distribution, validate_pcm, verified_config


def sleeping_renderer(pipe):
    pipe.send(("ok", {"ready": True}))
    pipe.recv()
    time.sleep(5)
    pipe.send(("ok", {"late": True}))


def exiting_renderer(pipe):
    pipe.close()


class LimitsAndLifecycle(unittest.TestCase):
    def test_rejects_wrong_hash_before_loading_backend(self):
        with tempfile.TemporaryDirectory() as name:
            model, config = Path(name) / "voice.onnx", Path(name) / "voice.json"
            model.write_bytes(b"invalid model")
            config.write_text("{}")
            with self.assertRaisesRegex(SpikeError, "model_or_config_hash"):
                verified_config(model, config)

    def test_rejects_oversized_model_without_reading_it(self):
        with tempfile.TemporaryDirectory() as name:
            model, config = Path(name) / "voice.onnx", Path(name) / "voice.json"
            with model.open("wb") as file:
                file.truncate(MAX_MODEL_BYTES + 1)
            config.write_text("{}")
            with self.assertRaisesRegex(SpikeError, "model_or_config_size"):
                verified_config(model, config)

    def test_pcm_bounds_and_silence(self):
        valid = np.array([1, -1], dtype=np.int16)
        validate_pcm(valid, RATE, 2)
        for data, rate, maximum, reason in [
            (valid, RATE, 1, "pcm_format_or_duration"),
            (valid, 16_000, 2, "pcm_format_or_duration"),
            (valid.reshape(1, 2), RATE, 2, "pcm_format_or_duration"),
            (valid.astype(np.float32), RATE, 2, "pcm_format_or_duration"),
            (np.zeros(2, dtype=np.int16), RATE, 2, "pcm_silent"),
        ]:
            with self.subTest(reason=reason, rate=rate, shape=data.shape):
                with self.assertRaisesRegex(SpikeError, reason):
                    validate_pcm(data, rate, maximum)

    def test_timeout_reaps_worker_and_late_result_is_unavailable(self):
        worker = Worker(sleeping_renderer)
        with self.assertRaisesRegex(SpikeError, "^timeout$"), worker:
            self.assertEqual({"ready": True}, worker.receive(5))
            worker.request(0, timeout=0.02)
        self.assertFalse(worker.process.is_alive())
        self.assertTrue(worker.pipe.closed)

    def test_cancel_during_request_discards_and_reaps(self):
        worker = Worker(sleeping_renderer)
        with self.assertRaisesRegex(SpikeError, "^cancelled$"), worker:
            worker.receive(5)
            stop_at = time.monotonic() + 0.03
            worker.request(0, cancelled=lambda: time.monotonic() >= stop_at)
        self.assertFalse(worker.process.is_alive())

    def test_worker_exit_is_a_failure(self):
        worker = Worker(exiting_renderer)
        with self.assertRaisesRegex(SpikeError, "^worker_exited$"), worker:
            worker.receive(5)
        self.assertFalse(worker.process.is_alive())

    def test_report_quantiles(self):
        self.assertEqual({"p50": 2.5, "p95": 30}, distribution([3, 1, 30, 2]))
