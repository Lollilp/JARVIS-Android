"""Check app payload, manifest, pinned notices and ELF 16 KiB load alignment."""
import hashlib
import struct
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from upstream_inputs import NOTICES, ORT_SHA

root = Path(sys.argv[1])
profile = sys.argv[2] if len(sys.argv) > 2 else "jarvis-sherpa-1.13.4"
assert profile in {"jarvis-sherpa-1.13.4", "microsoft-maven-1.27.0"}
upstream = profile == "microsoft-maven-1.27.0"
package = "io.jarvis.c63graphlab" + (".upstream" if upstream else "")
name = "denis-graph-upstream-unsigned.apk" if upstream else "denis-graph-unsigned.apk"
sha = ORT_SHA if upstream else "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533"
ort = "lib/arm64-v8a/libonnxruntime.so"
native = {ort, "lib/arm64-v8a/libc63graph.so"}
notices = {
    "ONNXRuntime-LICENSE.txt": "2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c",
    "ONNXRuntime-ThirdPartyNotices.txt": "0e07b95f3a8d6230037707c5c4a2b554d12c4cb67369669ac255635528ffcee2",
    "AndroidNDK-NOTICE.toolchain.txt": "789714a9076571c580cf531bdcebec776a4d889c12c3c1108adafc6e4338710a",
}
if upstream:
    notices.update(dict(NOTICES.values()))
expected = native | {"AndroidManifest.xml", "resources.arsc", "classes.dex"} | {
    "assets/notices/" + name for name in notices
}
with zipfile.ZipFile(root / name) as apk:
    assert set(apk.namelist()) == expected and len(apk.namelist()) == len(expected)
    for name in native:
        assert apk.getinfo(name).compress_type == zipfile.ZIP_STORED
        elf = apk.read(name)
        assert elf[:6] == b"\x7fELF\x02\x01"
        assert struct.unpack_from("<HH", elf, 16) == (3, 183)  # Shared object, AArch64.
        offset = struct.unpack_from("<Q", elf, 32)[0]
        size, count = struct.unpack_from("<HH", elf, 54)
        loads = 0
        for index in range(count):
            entry = struct.unpack_from("<IIQQQQQQ", elf, offset + index * size)
            kind, _, file_off, virt, *_, align = entry
            if kind == 1:
                loads += 1
                assert align >= 16384 and file_off % 16384 == virt % 16384
        assert loads > 0
    assert hashlib.sha256(apk.read(ort)).hexdigest() == sha
    dex = apk.read("classes.dex")
    assert all(field in dex for field in (sha.encode(), profile.encode(), b"ort_profile", b"ort_sha256"))
    for notice, digest in notices.items():
        assert hashlib.sha256(apk.read("assets/notices/" + notice)).hexdigest() == digest
assert (root / "permissions.txt").read_text().splitlines() == [f"package: {package}"]
badging = (root / "badging.txt").read_text()
for required in (f"name='{package}'", "minSdkVersion:'32'", "targetSdkVersion:'36'",
                 "native-code: 'arm64-v8a'"):
    assert required in badging, required
manifest = (root / "manifest.txt").read_text()
for required in ("allowBackup", "debuggable", "usesCleartextTraffic", "process", ":probe", "exported"):
    assert required in manifest, required
for false_attribute in ("allowBackup", "debuggable", "usesCleartextTraffic"):
    line = next(line for line in manifest.splitlines() if f":{false_attribute}(" in line)
    assert line.endswith("=false"), line
service = manifest.split("E: service", 1)[1]
assert any(":exported(" in line and line.endswith("=false") for line in service.splitlines())
if upstream:
    assert 'name="io.jarvis.c63graphlab.ProbeWorker"' in service or '="io.jarvis.c63graphlab.ProbeWorker"' in service
    assert "launchable-activity: name='io.jarvis.c63graphlab.LabActivity'" in badging
print(f"{profile}: APK payload, report identity, permissions, ABI, 16 KiB ELF and notice hashes passed")
