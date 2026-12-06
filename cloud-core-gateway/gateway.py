"""Single-instance Cloud Core Lab gateway. Run behind a private HTTPS reverse proxy."""

import argparse
from contextlib import closing
from decimal import Decimal, ROUND_CEILING
import hashlib
import hmac
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import ssl
import struct
import threading
import time

RATE = 16000
MIN_BYTES, MAX_BYTES = RATE // 2, RATE * 2 * 10
MAX_RESPONSE = 64 * 1024
MODEL = "gpt-transcribe"
PRICE_MICROS_PER_MINUTE = 4_500
# Each PCM fragment is <=10 s. Reserve more than twice the published price for a full minute.
RESERVE_MICROS = 10_000
MAX_BUDGET_MICROS = 5_000_000
VERIFICATION_VERSION = 1
VERIFICATION_ID = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
VARIANTS = {
    "none": {},
    "ru": {"languages[]": "ru"},
    "ru-vocabulary": {"languages[]": "ru", "keywords[]": "Джарвис"},
}
REPLIES = {
    400: "invalid_request", 401: "unauthorized", 402: "budget_exhausted",
    404: "not_found", 409: "duplicate_request", 413: "invalid_audio_length", 415: "invalid_audio_format",
    429: "rate_limited", 502: "provider_error", 503: "unavailable",
    504: "timeout",
}


class Failure(Exception):
    def __init__(self, status):
        super().__init__(status)
        self.status = status


class Ledger:
    def __init__(self, path, cap=MAX_BUDGET_MICROS, requests_per_minute=6):
        self.path = Path(path).resolve()
        self.cap = cap
        self.requests_per_minute = requests_per_minute

    @staticmethod
    def initialize(path):
        fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        os.close(fd)
        with closing(sqlite3.connect(path)) as db, db:
            db.executescript("""
                CREATE TABLE budget (id INTEGER PRIMARY KEY CHECK(id=1), micros INTEGER NOT NULL);
                INSERT INTO budget VALUES (1, 0);
                CREATE TABLE recent (second INTEGER NOT NULL);
            """)

    def connect(self):
        # Losing the volume must close the gateway, never create a fresh ledger.
        db = sqlite3.connect(self.path.as_uri() + "?mode=rw", uri=True, timeout=3)
        db.execute("PRAGMA synchronous=FULL")
        return db

    @staticmethod
    def reserved(db):
        row = db.execute("SELECT micros FROM budget WHERE id=1").fetchone()
        if row is None or type(row[0]) is not int or not 0 <= row[0] <= MAX_BUDGET_MICROS:
            raise Failure(503)
        return row[0]

    def reserve(self, paid, now=None, verification_id=None):
        tick = int(time.time()) if now is None else now
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            reserved = self.reserved(db)
            if paid and verification_id is not None:
                # Additive migration of the existing persistent ledger. The UUID and
                # reservation commit together before the upstream can be called.
                db.execute("CREATE TABLE IF NOT EXISTS verification_requests (id TEXT PRIMARY KEY) WITHOUT ROWID")
                if db.execute("SELECT 1 FROM verification_requests WHERE id=?", (verification_id,)).fetchone():
                    raise Failure(409)
            latest, = db.execute("SELECT max(second) FROM recent").fetchone()
            if latest is not None and latest > tick:
                raise Failure(429)
            db.execute("DELETE FROM recent WHERE second <= ?", (tick - 60,))
            count, = db.execute("SELECT count(*) FROM recent").fetchone()
            if count >= self.requests_per_minute:
                raise Failure(429)
            extra = RESERVE_MICROS if paid else 0
            if reserved + extra > self.cap:
                raise Failure(402)
            db.execute("UPDATE budget SET micros=micros+? WHERE id=1", (extra,))
            db.execute("INSERT INTO recent VALUES (?)", (tick,))
            if paid and verification_id is not None:
                db.execute("INSERT INTO verification_requests VALUES (?)", (verification_id,))
        return reserved + extra


def multipart(pcm, variant, boundary):
    fields = {"model": MODEL, "response_format": "json", **VARIANTS[variant]}
    wave_header = struct.pack("<4sI4s4sIHHIIHH4sI", b"RIFF", len(pcm) + 36, b"WAVE",
                              b"fmt ", 16, 1, 1, RATE, RATE * 2, 2, 16, b"data", len(pcm))
    chunks = []
    for name, value in fields.items():
        chunks.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
    chunks.append(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="sample.wav"\r\n'
                  'Content-Type: audio/wav\r\n\r\n'.encode())
    return [*chunks, wave_header, pcm, f"\r\n--{boundary}--\r\n".encode()]


def estimate_usage(usage, pcm_bytes):
    if isinstance(usage, dict) and usage.get("type") == "duration":
        seconds = usage.get("seconds")
        if type(seconds) in (int, float) and 0 <= seconds <= 60:
            return int((Decimal(str(seconds)) * PRICE_MICROS_PER_MINUTE / 60)
                       .to_integral_value(rounding=ROUND_CEILING)), "provider_duration"
    bytes_per_minute = RATE * 2 * 60
    return (pcm_bytes * PRICE_MICROS_PER_MINUTE + bytes_per_minute - 1) // bytes_per_minute, "duration_estimate"


class OpenAI:
    paid = True

    def __init__(self, api_key):
        self.api_key = api_key

    def transcribe(self, pcm, variant):
        boundary = secrets.token_hex(20)
        chunks = multipart(pcm, variant, boundary)
        connection = http.client.HTTPSConnection("api.openai.com", timeout=12)
        try:
            connection.request("POST", "/v1/audio/transcriptions", body=iter(chunks), headers={
                "Authorization": f"Bearer {self.api_key}",
                "Content-Type": f"multipart/form-data; boundary={boundary}",
                "Content-Length": str(sum(map(len, chunks))),
                "Accept": "application/json",
            })
            with connection.getresponse() as response:
                if response.status != 200:
                    raise Failure(504 if response.status in (408, 504) else 502)
                data = response.read(MAX_RESPONSE + 1)
            if len(data) > MAX_RESPONSE:
                raise Failure(502)
            result = json.loads(data)
            if not isinstance(result, dict) or not isinstance(result.get("text"), str):
                raise Failure(502)
            text = result["text"]
            if len(text) > 4096:
                raise Failure(502)
            cost, basis = estimate_usage(result.get("usage"), len(pcm))
            return text, cost, basis
        except TimeoutError as exc:
            raise Failure(504) from exc
        except (OSError, http.client.HTTPException, UnicodeError, ValueError) as exc:
            raise Failure(502) from exc
        finally:
            connection.close()


class Mock:
    paid = False

    def transcribe(self, pcm, variant):
        return "привет джарвис", 0, "mock"


class Gateway(ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 16

    def __init__(self, address, token_digest, ledger, upstream):
        self.token_digest, self.ledger, self.upstream = token_digest, ledger, upstream
        self.slots = threading.BoundedSemaphore(4)
        super().__init__(address, Handler)

    def get_request(self):
        client, address = super().get_request()
        client.settimeout(15)
        return client, address

    def process_request(self, request, address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, address):
        try:
            super().process_request_thread(request, address)
        finally:
            self.slots.release()

    def handle_error(self, request, client_address):
        # Request headers, bytes and exception details must stay out of process logs.
        pass


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def handle_expect_100(self):
        self.reply(400, {"error": "invalid_request"})
        return False

    def field(self, name):
        values = self.headers.get_all(name, [])
        return values[0] if len(values) == 1 else None

    def reply(self, status, payload):
        body = json.dumps(payload, separators=(",", ":")).encode()
        self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store, no-transform")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"ok": True})
        else:
            self.reply(404, {"error": REPLIES[404]})

    def do_POST(self):
        started = time.monotonic()
        pcm = None
        try:
            verification = self.path == "/v1/verify"
            if not verification and self.path != "/v1/recognize":
                raise Failure(404)
            auth = self.field("Authorization") or ""
            if not re.fullmatch(r"Bearer [0-9a-f]{64}", auth):
                raise Failure(401)
            if not hmac.compare_digest(hashlib.sha256(auth[7:].encode()).hexdigest(),
                                       self.server.token_digest):
                raise Failure(401)
            variant = self.field("X-Lab-Variant")
            if variant not in VARIANTS or self.headers.get_all("Transfer-Encoding"):
                raise Failure(400)
            verification_id = None
            if verification:
                verification_id = self.field("X-Lab-Request-ID") or ""
                if (self.field("X-Lab-Protocol") != str(VERIFICATION_VERSION)
                        or not VERIFICATION_ID.fullmatch(verification_id) or variant != "none"):
                    raise Failure(400)
            if self.field("Content-Type") != "application/octet-stream":
                raise Failure(415)
            length = self.field("Content-Length") or ""
            if not re.fullmatch(r"[0-9]{1,6}", length):
                raise Failure(413)
            count = int(length)
            if not MIN_BYTES <= count <= MAX_BYTES or count % 2:
                raise Failure(413)
            pcm = bytearray(count)
            view = memoryview(pcm)
            received = 0
            while received < count:
                if time.monotonic() - started >= 6:
                    raise Failure(504)
                self.connection.settimeout(max(0.1, 6 - (time.monotonic() - started)))
                n = self.rfile.readinto1(view[received:])
                if not n:
                    raise Failure(400)
                received += n
            self.connection.settimeout(15)
            reserved = self.server.ledger.reserve(self.server.upstream.paid, verification_id=verification_id)
            upstream_start = time.monotonic_ns()
            text, cost, basis = self.server.upstream.transcribe(pcm, variant)
            provider_ms = (time.monotonic_ns() - upstream_start) // 1_000_000
            payload = {"text": text, "mock": not self.server.upstream.paid, "variant": variant,
                       "provider_ms": provider_ms, "gateway_ms": int((time.monotonic() - started) * 1000),
                       "estimated_micros": cost, "estimate_basis": basis, "reserved_total_micros": reserved}
            if verification:
                payload.update(version=VERIFICATION_VERSION, request_id=verification_id)
            self.reply(200, payload)
        except Failure as exc:
            self.reply(exc.status, {"error": REPLIES[exc.status]})
        except TimeoutError:
            self.reply(504, {"error": REPLIES[504]})
        except sqlite3.Error:
            self.reply(503, {"error": REPLIES[503]})
        finally:
            if pcm is not None:
                pcm[:] = b"\0" * len(pcm)


def upstream_from_environment():
    mode = os.environ.get("LAB_UPSTREAM", "mock")
    if mode == "mock":
        return Mock()
    if (mode != "openai" or os.environ.get("LAB_ENABLE_PAID_API") != "approved"
            or not os.environ.get("OPENAI_API_KEY")):
        raise SystemExit("Live upstream requires explicit server opt-in and a server-side API key.")
    return OpenAI(os.environ["OPENAI_API_KEY"])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--init-db", action="store_true")
    args = parser.parse_args()
    database = Path(os.environ.get("LAB_DB", "lab-ledger.sqlite3"))
    if args.init_db:
        Ledger.initialize(database)
        return
    digest = os.environ.get("LAB_TOKEN_SHA256", "")
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise SystemExit("Configure LAB_TOKEN_SHA256.")
    cap = int(os.environ.get("LAB_BUDGET_MICROS", MAX_BUDGET_MICROS))
    if not 0 <= cap <= MAX_BUDGET_MICROS:
        raise SystemExit("Invalid server budget.")
    upstream = upstream_from_environment()
    host = os.environ.get("LAB_BIND", "127.0.0.1")
    cert, key = os.environ.get("LAB_TLS_CERT"), os.environ.get("LAB_TLS_KEY")
    if bool(cert) != bool(key):
        raise SystemExit("Configure both TLS file paths.")
    if not cert and host not in ("127.0.0.1", "localhost") and os.environ.get("LAB_BEHIND_HTTPS") != "yes":
        raise SystemExit("Use TLS or an explicitly configured private HTTPS proxy.")
    ledger = Ledger(database, cap)
    try:
        with closing(ledger.connect()) as db:
            ledger.reserved(db)
    except (sqlite3.Error, Failure):
        raise SystemExit("Budget ledger is missing, locked or invalid.") from None
    with Gateway((host, int(os.environ.get("PORT", "8080"))), digest, ledger, upstream) as server:
        if cert:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.minimum_version = ssl.TLSVersion.TLSv1_2
            tls.load_cert_chain(cert, key)
            # Wrap per accepted socket with its timeout, rather than blocking the listener.
            server.socket = tls.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
        server.serve_forever()


if __name__ == "__main__":
    main()
