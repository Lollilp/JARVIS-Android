#!/usr/bin/env python3
"""Verify and stage the Microsoft Android AAR and the notices that ship with its exact NuGet copy."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from xml.etree import ElementTree
from zipfile import ZipFile

AAR_SHA = "077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb"
NUGET_SHA = "c725e8cefdfe4de08befb9f79b3f218c162439cdcdb97cbbb5192888d58ea669"
ORT_SHA = "12c870ee77349d0e80e0d85eb293849ebe8f56717a81eec62b53ecb1446e7de8"
ORT_SIZE = 27_985_944
HEADER_SHA = "c4ed26d7bbc7b649c1c38622424d88dfb1a28e3d3594c5f1456cf458814e8381"
SOURCE_SHA = "8f0278c77bf44b0cc83c098c6c722b92a36ac4b5"
NUGET_AAR = "runtimes/android/native/onnxruntime.aar"
ORT_ENTRY = "jni/arm64-v8a/libonnxruntime.so"
NOTICES = {
    "LICENSE": ("ONNXRuntime-LICENSE.txt", "c250d6278f0b47a6439fb7592b08b58a55eb9f535aa49a1db63211c3f982b674"),
    "ThirdPartyNotices.txt": ("ONNXRuntime-ThirdPartyNotices.txt", "fb0af774b4d7cffc5b9d046f2aaeade2f37df2f80abf8033c95dfffcc77a8866"),
}


def check_hash(value, expected, label):
    if value != expected:
        raise ValueError(f"{label} hash mismatch")


def hash_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inspect(aar, nuget):
    check_hash(hash_file(aar), AAR_SHA, "Microsoft AAR")
    check_hash(hash_file(nuget), NUGET_SHA, "Microsoft NuGet")

    with ZipFile(nuget) as package:
        nested_sha = hashlib.sha256(package.read(NUGET_AAR)).hexdigest()
        check_hash(nested_sha, AAR_SHA, "NuGet Android payload")
        metadata = ElementTree.fromstring(package.read("Microsoft.ML.OnnxRuntime.nuspec"))
        release = metadata.find("{*}metadata")
        repository = release.find("{*}repository")
        notes = release.findtext("{*}releaseNotes")
        if (release.findtext("{*}id") != "Microsoft.ML.OnnxRuntime"
                or release.findtext("{*}version") != "1.27.0"
                or repository.get("commit") != SOURCE_SHA
                or "buildId=1263613" not in notes):
            raise ValueError("wrong Microsoft release metadata")
        notices = {}
        for name, (apk_name, expected) in NOTICES.items():
            data = package.read(name)
            check_hash(hashlib.sha256(data).hexdigest(), expected, name)
            notices[apk_name] = data

    with ZipFile(aar) as package:
        c_api = package.read("headers/onnxruntime_c_api.h")
        check_hash(hashlib.sha256(c_api).hexdigest(), HEADER_SHA, "C API header")
        if not re.search(rb"(?m)^#define ORT_API_VERSION 27\s*$", c_api):
            raise ValueError("wrong header API")
        library = package.read(ORT_ENTRY)
        check_hash(hashlib.sha256(library).hexdigest(), ORT_SHA, "Microsoft ARM64 library")
        if len(library) != ORT_SIZE or b"git-commit-id=" + SOURCE_SHA[:10].encode() not in library:
            raise ValueError("wrong library size or source identifier")

    return library, notices


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("aar", type=Path)
    parser.add_argument("nuget", type=Path)
    parser.add_argument("--stage", type=Path, help="stage only the audited ARM64 ELF and both original notices")
    args = parser.parse_args()
    native, notices = inspect(args.aar, args.nuget)
    if args.stage is not None:
        library_dir = args.stage / "lib" / "arm64-v8a"
        notice_dir = args.stage / "assets" / "notices"
        (library_dir / "libonnxruntime.so").write_bytes(native)
        for name, data in notices.items():
            (notice_dir / name).write_bytes(data)
    print(json.dumps({"aar_sha256": AAR_SHA, "nuget_sha256": NUGET_SHA,
                      "ort_sha256": ORT_SHA, "ort_bytes": ORT_SIZE, "source_commit": SOURCE_SHA,
                      "microsoft_build_id": 1263613, "header_api": 27}, sort_keys=True))


if __name__ == "__main__":
    main()
