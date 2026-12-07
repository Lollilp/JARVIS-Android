#!/usr/bin/env python3
"""Verify the one selected source package and inventory its declarations without extracting or building."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import tarfile

DSC_NAME = "onnxruntime_1.27.0+dfsg-1.dsc"
SOURCE_NAME = "onnxruntime_1.27.0+dfsg.orig.tar.xz"
DEBIAN_NAME = "onnxruntime_1.27.0+dfsg-1.debian.tar.xz"
DSC_SHA = "7421ee0837cd954c6279e61c2dfa70013461d12452afee6b763afb90aedcadb0"
SOURCE_SHA = "c0a0a2638ae85e1cdb29f30d0d970dbb6c10120493d474242d385dfc7bcb5b6d"
DEBIAN_SHA = "2e1a4f5791e1b90a47b8d3f8fa75250e4cc79e1ddf15da3ece848ff4ea45677e"
HEADER_SHA = "c4ed26d7bbc7b649c1c38622424d88dfb1a28e3d3594c5f1456cf458814e8381"
ROOT = "microsoft-onnxruntime-8f0278c/"
HEADER = "include/onnxruntime/core/session/onnxruntime_c_api.h"
MPL_HEADERS = {
    "include/onnxruntime/core/platform/Barrier.h",
    "include/onnxruntime/core/platform/EigenNonBlockingThreadPool.h",
}
SOURCE_MEMBERS = MPL_HEADERS | {
    "VERSION_NUMBER", HEADER, "LICENSE", "ThirdPartyNotices.txt", "cmake/deps.txt",
    "cmake/patches/eigen/s390x-build.patch", "cmake/patches/eigen/s390x-build-werror.patch",
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def verified(path, expected):
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise ValueError(f"SHA-256 mismatch for {path.name}")


def inventory(path, prefix, wanted):
    selected = {}
    bytes_total = 0
    count = 0
    with tarfile.open(path, "r|xz") as archive:
        for item in archive:
            if not item.isfile():
                continue
            count += 1
            bytes_total += item.size
            if not item.name.startswith(prefix):
                raise ValueError("unexpected archive prefix")
            name = item.name.removeprefix(prefix)
            if name in wanted:
                if name in selected:
                    raise ValueError("duplicate evidence file")
                with archive.extractfile(item) as stream:
                    selected[name] = stream.read()
    if set(selected) != wanted:
        raise ValueError("missing evidence files")
    return selected, {"regular_files": count, "regular_bytes": bytes_total}


def declare(lock):
    result = {}
    for line in lock.decode().splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        name, url, digest = line.split(";")
        if name in result or not re.fullmatch(r"[0-9a-f]{40}", digest):
            raise ValueError(f"bad dependency declaration: {name}")
        result[name] = {"url": url, "declared_sha1": digest}
    return result


def audit(directory, build_volume=None):
    verified(directory / DSC_NAME, DSC_SHA)
    verified(directory / SOURCE_NAME, SOURCE_SHA)
    verified(directory / DEBIAN_NAME, DEBIAN_SHA)
    source, footprint = inventory(directory / SOURCE_NAME, ROOT, SOURCE_MEMBERS)
    debian, _ = inventory(directory / DEBIAN_NAME, "", {"debian/copyright"})
    api = re.search(rb"(?m)^#define ORT_API_VERSION ([0-9]+)\s*$", source[HEADER])
    if source["VERSION_NUMBER"].strip() != b"1.27.0" or not api or api[1] != b"27" or sha(source[HEADER]) != HEADER_SHA:
        raise ValueError("unexpected upstream version or C API")
    files_with_mpl_markers = [
        path for path in sorted(MPL_HEADERS)
        if b"MPL-2.0" in source[path] or b"Public License v. 2.0" in source[path]
    ]
    if set(files_with_mpl_markers) != MPL_HEADERS:
        raise ValueError("missing expected MPL header marker")
    result = {
        "package": "1.27.0+dfsg-1", "header_api": 27, "source_sha256": SOURCE_SHA,
        "archive_contents": footprint, "evidence_sha256": {path: sha(blob) for path, blob in (source | debian).items()},
        "mpl_source_headers": files_with_mpl_markers,
        "declarations_scope": "upstream CMake declarations, not an Android link or license closure",
        "declarations": declare(source["cmake/deps.txt"]),
    }
    if build_volume is not None:
        free = shutil.disk_usage(build_volume).free
        result["storage_preflight"] = {
            "free_bytes": free, "minimum_source_payload_bytes": footprint["regular_bytes"],
            "source_payload_fits": free >= footprint["regular_bytes"],
        }
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source_directory", type=Path, help="directory containing the three Debian artifacts")
    parser.add_argument("--build-volume", type=Path, help="check available bytes for the proposed full extraction")
    args = parser.parse_args()
    print(json.dumps(audit(args.source_directory, args.build_volume), indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
