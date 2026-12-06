#!/usr/bin/env python3
"""Restore the encrypted Communications PKCS#12 backup into a new private directory."""
import argparse
import base64
from getpass import getpass
import json
import os
from pathlib import Path

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.pbkdf2 import PBKDF2HMAC


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("backup", type=Path)
    parser.add_argument("private_directory", type=Path)
    args = parser.parse_args()
    encrypted = args.backup.read_bytes()
    if not 44 <= len(encrypted) <= 64 * 1024:
        parser.error("Unexpected backup size")
    password = getpass("Recovery passphrase: ").strip().encode()
    key = PBKDF2HMAC(
        algorithm=hashes.SHA256(), length=32, salt=encrypted[:16], iterations=600000
    ).derive(password)
    plain = AESGCM(key).decrypt(encrypted[16:28], encrypted[28:], b"JARVIS-COMMS-BETA6-PKCS12-v1")
    payload = json.loads(plain)
    if set(payload) != {"PKCS12", "PASSWORD"}:
        parser.error("Unexpected backup contents")
    files = {
        "communications-beta6.p12": base64.b64decode(payload["PKCS12"], validate=True),
        "store-pass": base64.b64decode(payload["PASSWORD"], validate=True),
    }
    args.private_directory.mkdir(mode=0o700)
    for name, contents in files.items():
        path = args.private_directory / name
        with open(path, "xb", opener=lambda filename, flags: os.open(filename, flags, 0o600)) as output:
            output.write(contents)


if __name__ == "__main__":
    main()
