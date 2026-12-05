"""Pack and sign a compiled JARVIS language library using an offline Ed25519 key."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import struct
import subprocess
import tempfile

DOMAIN = b"JARVIS-LANGUAGE-LIBRARY-V2"
MAX_BYTES = 64 * 1024


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("library", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--key", required=True, type=Path)
    parser.add_argument("--pass-file", type=Path)
    parser.add_argument("--min-protocol", type=int, default=1)
    parser.add_argument("--max-protocol", type=int, default=1)
    args = parser.parse_args()
    payload = args.library.read_bytes()
    library = json.loads(payload)
    version = library["libraryVersion"]
    schema = library["schemaVersion"]
    if (type(version) is not int or version <= 0 or schema != 1 or not 0 < len(payload) <= MAX_BYTES
            or not 1 <= args.min_protocol <= args.max_protocol):
        parser.error("Invalid library version, schema, or compatibility range")
    manifest = DOMAIN + struct.pack(">5i", schema, args.min_protocol, args.max_protocol, version, len(payload))
    manifest += sha256(payload).digest()
    command = ["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", str(args.key)]
    if args.pass_file:
        command += ["-passin", f"file:{args.pass_file}"]
    with tempfile.TemporaryDirectory(prefix="jarvis-library-") as work:
        manifest_path = Path(work) / "manifest.bin"
        manifest_path.write_bytes(manifest)
        signature = subprocess.run(command + ["-in", str(manifest_path)], capture_output=True, check=True).stdout
    if len(signature) != 64:
        raise ValueError("The signing key must be Ed25519")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(manifest + signature + payload)


if __name__ == "__main__":
    main()
