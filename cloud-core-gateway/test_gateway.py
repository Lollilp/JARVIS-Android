import concurrent.futures
import hashlib
import http.client
import json
from pathlib import Path
import sqlite3
import ssl
import subprocess
import tempfile
import threading
import unittest
from unittest.mock import patch
import wave
from io import BytesIO

import gateway

TOKEN = "ab" * 32
DIGEST = hashlib.sha256(TOKEN.encode()).hexdigest()
PCM = bytes((i % 251 for i in range(gateway.MIN_BYTES)))


class FakePaid:
    paid = True

    def __init__(self):
        self.calls = []
        self.fail = None

    def transcribe(self, pcm, variant):
        self.calls.append((hashlib.sha256(pcm).hexdigest(), variant))
        if self.fail:
            raise gateway.Failure(self.fail)
        return "привет джарвис", 12, "duration_estimate"


class GatewayTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "budget.sqlite3"
        gateway.Ledger.initialize(self.path)
        self.fake = FakePaid()
        self.ledger = gateway.Ledger(self.path, cap=gateway.RESERVE_MICROS * 2)
        self.http = gateway.Gateway(("127.0.0.1", 0), DIGEST, self.ledger, self.fake)
        self.thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.http.shutdown()
        self.http.server_close()
        self.thread.join()
        self.tmp.cleanup()

    def request(self, payload=PCM, token=TOKEN, variant="ru", *, path="/v1/recognize", **extra):
        headers = {"Content-Type": "application/octet-stream", "Authorization": "Bearer " + token,
                   "X-Lab-Variant": variant, **extra}
        with_http = http.client.HTTPConnection("127.0.0.1", self.http.server_port, timeout=4)
        try:
            with_http.request("POST", path, payload, headers)
            with with_http.getresponse() as response:
                self.assertIn("no-store", response.getheader("Cache-Control"))
                return response.status, json.loads(response.read())
        finally:
            with_http.close()

    def test_only_identical_bytes_and_allowlisted_variant_reach_upstream(self):
        for variant in ("none", "ru-vocabulary"):
            status, data = self.request(variant=variant)
            self.assertEqual(status, 200)
            self.assertEqual(data["variant"], variant)
            self.assertFalse(data["mock"])
        digest = hashlib.sha256(PCM).hexdigest()
        self.assertEqual(self.fake.calls, [(digest, "none"), (digest, "ru-vocabulary")])

    def verify(self, request_id="00000000-0000-4000-8000-000000000001", version="1", variant="none"):
        return self.request(variant=variant, path="/v1/verify",
                            **{"X-Lab-Protocol": version, "X-Lab-Request-ID": request_id})

    def test_verify_protocol_binds_request_without_sending_instructions_upstream(self):
        request_id = "00000000-0000-4000-8000-000000000011"
        for version, candidate, variant in (("2", request_id, "none"), ("1", "bad", "none"),
                                             ("1", request_id, "ru-vocabulary")):
            self.assertEqual(self.verify(candidate, version, variant)[0], 400)
        self.assertEqual(self.request(path="/v1/verify/")[0], 404)
        self.assertFalse(self.fake.calls)
        status, reply = self.verify(request_id)
        self.assertEqual(status, 200)
        self.assertEqual(reply["version"], 1)
        self.assertEqual(reply["request_id"], request_id)
        self.assertEqual(reply["variant"], "none")
        self.assertEqual(self.fake.calls, [(hashlib.sha256(PCM).hexdigest(), "none")])

    def test_parallel_retry_and_new_ledger_instance_cannot_charge_same_verification_twice(self):
        self.assertEqual(self.request()[0], 200)  # An existing ledger has already reserved funds.
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            statuses = list(pool.map(lambda _: self.verify()[0], range(2)))
        self.assertEqual(sorted(statuses), [200, 409])
        self.http.ledger = gateway.Ledger(self.path, cap=gateway.RESERVE_MICROS * 2)
        self.assertEqual(self.verify()[0], 409)
        self.assertEqual(self.verify("00000000-0000-4000-8000-000000000002")[0], 402)
        self.assertEqual(len(self.fake.calls), 2)
        with sqlite3.connect(self.path) as db:
            self.assertEqual(db.execute("SELECT micros FROM budget").fetchone()[0], gateway.RESERVE_MICROS * 2)
            self.assertEqual(db.execute("SELECT count(*) FROM verification_requests").fetchone()[0], 1)

    def test_timed_out_verification_is_never_retried_upstream(self):
        self.fake.fail = 504
        self.assertEqual(self.verify()[0], 504)
        self.fake.fail = None
        self.assertEqual(self.verify()[0], 409)
        self.assertEqual(len(self.fake.calls), 1)

    def test_rejects_unauthorized_invalid_variant_non_pcm_and_oversize(self):
        self.assertEqual(self.request(token="cd" * 32)[0], 401)
        self.assertEqual(self.request(variant="custom prompt")[0], 400)
        self.assertEqual(self.request(**{"Content-Type": "audio/wav"})[0], 415)
        for body in (b"", b"x" * (gateway.MIN_BYTES + 1), b"x" * (gateway.MAX_BYTES + 2)):
            self.assertEqual(self.request(payload=body)[0], 413)
        self.assertFalse(self.fake.calls)

    def test_budget_is_persisted_and_failed_request_keeps_reservation(self):
        self.assertEqual(self.request()[0], 200)
        self.fake.fail = 504
        self.assertEqual(self.request(), (504, {"error": "timeout"}))
        self.http.ledger = gateway.Ledger(self.path, cap=gateway.RESERVE_MICROS * 2)
        self.assertEqual(self.request(), (402, {"error": "budget_exhausted"}))
        self.assertEqual(len(self.fake.calls), 2)
        with sqlite3.connect(self.path) as db:
            self.assertEqual(db.execute("SELECT micros FROM budget").fetchone()[0], gateway.RESERVE_MICROS * 2)

    def test_mock_is_labeled_and_rate_limited_without_charging(self):
        self.http.upstream = gateway.Mock()
        self.http.ledger = gateway.Ledger(self.path, requests_per_minute=1)
        status, mock = self.request()
        self.assertEqual(status, 200)
        self.assertTrue(mock["mock"])
        self.assertEqual(mock["reserved_total_micros"], 0)
        self.assertEqual(self.request()[0], 429)

    def test_missing_database_closes_gateway_before_upstream(self):
        self.http.ledger = gateway.Ledger(Path(self.tmp.name) / "missing.sqlite3")
        self.assertEqual(self.request()[0], 503)
        self.assertFalse(self.fake.calls)

    def test_corrupt_ledger_row_cannot_reach_upstream(self):
        with sqlite3.connect(self.path) as db:
            db.execute("UPDATE budget SET micros=-1 WHERE id=1")
        self.assertEqual(self.request(), (503, {"error": "unavailable"}))
        self.assertFalse(self.fake.calls)

    def test_locked_budget_database_cannot_reach_upstream(self):
        with sqlite3.connect(self.path) as db:
            db.execute("BEGIN EXCLUSIVE")
            self.assertEqual(self.request(), (503, {"error": "unavailable"}))
            self.assertFalse(self.fake.calls)

    def test_https_listener_rejects_untrusted_certificate_and_accepts_mock(self):
        root = Path(self.tmp.name)
        key, cert = root / "tls.key", root / "tls.pem"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
                        "-keyout", str(key), "-out", str(cert)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        server_context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server_context.load_cert_chain(cert, key)
        client_context = ssl.create_default_context(cafile=str(cert))
        with gateway.Gateway(("127.0.0.1", 0), DIGEST, self.ledger, gateway.Mock()) as server:
            server.socket = server_context.wrap_socket(server.socket, server_side=True,
                                                      do_handshake_on_connect=False)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                untrusted = http.client.HTTPSConnection("localhost", server.server_port, timeout=3)
                try:
                    with self.assertRaises(ssl.SSLCertVerificationError):
                        untrusted.request("GET", "/health")
                finally:
                    untrusted.close()
                client = http.client.HTTPSConnection("localhost", server.server_port,
                                                     context=client_context, timeout=3)
                try:
                    client.request("POST", "/v1/recognize", PCM, {
                        "Authorization": "Bearer " + TOKEN,
                        "Content-Type": "application/octet-stream",
                        "X-Lab-Variant": "none",
                    })
                    with client.getresponse() as result:
                        self.assertEqual(result.status, 200)
                        self.assertTrue(json.loads(result.read())["mock"])
                finally:
                    client.close()
            finally:
                server.shutdown()
                thread.join()

    def test_concurrent_reservation_has_one_winner(self):
        ledger = gateway.Ledger(self.path, cap=gateway.RESERVE_MICROS)

        def attempt(_):
            try:
                return ledger.reserve(True, now=1234)
            except gateway.Failure as exc:
                return exc.status

        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            outcomes = list(pool.map(attempt, range(8)))
        self.assertEqual(outcomes.count(gateway.RESERVE_MICROS), 1)
        self.assertEqual(outcomes.count(402), 7)


class UpstreamTest(unittest.TestCase):
    def test_gpt_transcribe_duration_pricing_and_fallback(self):
        self.assertEqual(gateway.estimate_usage({"type": "duration", "seconds": 1.5}, len(PCM)),
                         (113, "provider_duration"))
        self.assertEqual(gateway.estimate_usage(None, gateway.MAX_BYTES), (750, "duration_estimate"))

    def test_wav_wrapper_keeps_samples_and_variants_control_fields(self):
        for variant in gateway.VARIANTS:
            chunks = gateway.multipart(PCM, variant, "test-boundary")
            headers = b"".join(chunks[:-3]).decode()
            for field in {name for values in gateway.VARIANTS.values() for name in values}:
                self.assertEqual(f'name="{field}"' in headers, field in gateway.VARIANTS[variant])
            with wave.open(BytesIO(chunks[-3] + chunks[-2]), "rb") as wav:
                self.assertEqual(wav.getframerate(), 16000)
                self.assertEqual(wav.getnchannels(), 1)
                self.assertEqual(wav.getsampwidth(), 2)
                self.assertEqual(wav.readframes(wav.getnframes()), PCM)

    def test_live_configuration_is_opt_in(self):
        with patch.dict("os.environ", {}, clear=True):
            self.assertFalse(gateway.upstream_from_environment().paid)
        with patch.dict("os.environ", {"LAB_UPSTREAM": "openai"}, clear=True):
            with self.assertRaises(SystemExit):
                gateway.upstream_from_environment()

    def test_provider_error_body_is_never_forwarded_and_no_retry(self):
        with patch.object(gateway.http.client, "HTTPSConnection") as constructor:
            connection = constructor.return_value
            response = connection.getresponse.return_value.__enter__.return_value
            response.status = 500
            with self.assertRaises(gateway.Failure) as exc:
                gateway.OpenAI("test-placeholder").transcribe(PCM, "none")
            self.assertEqual(exc.exception.status, 502)
            connection.request.assert_called_once()
            response.read.assert_not_called()

    def test_provider_request_uses_server_key_and_only_fixed_target(self):
        with patch.object(gateway.http.client, "HTTPSConnection") as constructor:
            connection = constructor.return_value
            response = connection.getresponse.return_value.__enter__.return_value
            response.status = 200
            response.read.return_value = b'{"text":"synthetic test"}'
            text, _, basis = gateway.OpenAI("test-placeholder").transcribe(PCM, "none")
            constructor.assert_called_once_with("api.openai.com", timeout=12)
            args, kwargs = connection.request.call_args
            self.assertEqual(args, ("POST", "/v1/audio/transcriptions"))
            self.assertEqual(kwargs["headers"]["Authorization"], "Bearer test-placeholder")
            self.assertIn(b'\r\ngpt-transcribe\r\n', b"".join(kwargs["body"]))
            self.assertEqual(text, "synthetic test")
            self.assertEqual(basis, "duration_estimate")


if __name__ == "__main__":
    unittest.main()
