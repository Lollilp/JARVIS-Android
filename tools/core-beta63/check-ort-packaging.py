#!/usr/bin/env python3
"""Check four native packaging stages. Emit metadata only; never publish binaries."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZipFile

SOURCE = "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533"
STRIPPED = "f9aefe58b331128fd33366f8c81218fe6dd5da5028a54438e5b301b23cb2f6ad"
ENTRY = "lib/arm64-v8a/libonnxruntime.so"

def record(data):
    return {"size": len(data), "sha256": hashlib.sha256(data).hexdigest()}

def intermediate(root, stage):
    candidates = sorted((root / stage / "release").rglob(ENTRY))
    if len(candidates) != 1:
        raise ValueError(f"{stage}: expected exactly one ORT, found {len(candidates)}")
    return record(candidates[0].read_bytes())

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--mode", choices=("control", "preserve"), required=True)
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args()
    app = Path("app")
    root = app / "build/intermediates"
    with ZipFile(app / "build/outputs/apk/release/app-release-unsigned.apk") as z:
        if z.namelist().count(ENTRY) != 1:
            raise ValueError("Expected one ORT APK entry")
        packaged = record(z.read(ENTRY))
    stages = {
        "source": record((app / "src/main/jniLibs/arm64-v8a/libonnxruntime.so").read_bytes()),
        "merged": intermediate(root, "merged_native_libs"),
        "stripped": intermediate(root, "stripped_native_libs"),
        "apk": packaged,
    }
    expected = [SOURCE, SOURCE] + [STRIPPED if args.mode == "control" else SOURCE] * 2
    passed = [v["sha256"] for v in stages.values()] == expected
    result = {"mode": args.mode, "stages": stages, "expected_sha256": expected, "pass": passed}
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))
    if not passed:
        raise SystemExit("ORT stage identity check failed; stop before signing")

if __name__ == "__main__":
    main()
