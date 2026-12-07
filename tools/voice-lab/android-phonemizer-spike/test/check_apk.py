"""Verify the exact content of the intermediate local unsigned build."""
import stat
import sys
from pathlib import Path
from zipfile import ZipFile

apk, assets, permissions = map(Path, sys.argv[1:])
files = {f"assets/{path.relative_to(assets)}": path for path in assets.rglob("*") if path.is_file()}
with ZipFile(apk) as archive:
    entries = [item for item in archive.infolist() if not item.is_dir()]
    manifest = {"AndroidManifest.xml", "resources.arsc", "classes.dex"}
    native = {f"lib/arm64-v8a/{name}" for name in ("libc63probe.so", "libonnxruntime.so")}
    allowed = set(files) | manifest | native
    assert len(entries) == len(allowed), "duplicate or absent APK entries"
    assert {item.filename for item in entries} == allowed, "unexpected APK content"
    for item in entries:
        assert not stat.S_ISLNK(item.external_attr >> 16)
        if item.filename in files:
            assert archive.read(item) == files[item.filename].read_bytes(), item.filename
        if item.filename in native:
            with archive.open(item) as stream:
                elf = stream.read(20)
                assert elf[:6] == b"\x7fELF\x02\x01" and elf[18:20] == b"\xb7\x00"
assert permissions.read_text(encoding="utf-8").splitlines() == ["package: io.jarvis.c63phonemizer"]
print(f"APK content verified: {len(files)} pinned data files, 2 ARM64 ELF libraries, no permissions")
