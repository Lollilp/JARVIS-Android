#!/usr/bin/env bash
# Sign the isolated test APK and require the pinned installed certificate.
set -euo pipefail
unsigned=${1:?Usage: package-apk.sh unsigned.apk output-directory}
output=${2:?Missing output directory}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}
bt="$sdk/build-tools/37.0.0"
here="$(cd "$(dirname "$0")" && pwd)"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
umask 077
: "${CLOUD_LAB_SIGNING_P12_BASE64:?Compatible Cloud Lab signing key required}"
: "${CLOUD_LAB_SIGNING_PASSWORD:?Cloud Lab signing password required}"
printf '%s' "$CLOUD_LAB_SIGNING_P12_BASE64" | base64 --decode > "$temp/signing.p12"
unset CLOUD_LAB_SIGNING_P12_BASE64
mkdir "$temp/artifact"
apk="$temp/artifact/JARVIS-Cloud-Core-Lab-0.2.2-arm64.apk"
"$bt/zipalign" -P 16 -f 4 "$unsigned" "$apk"
"$bt/apksigner" sign --ks "$temp/signing.p12" --ks-key-alias cloud-core-lab \
  --ks-pass env:CLOUD_LAB_SIGNING_PASSWORD --v4-signing-enabled false "$apk"
unset CLOUD_LAB_SIGNING_PASSWORD
bash "$here/verify-apk-certificate.sh" "$apk" > "$temp/artifact/signature.txt"
"$bt/zipalign" -c -P 16 4 "$apk"
"$bt/aapt2" dump badging "$apk" > "$temp/badging.txt"
grep -F "package: name='com.desmond.cloudcore.lab' versionCode='14' versionName='0.2.2'" "$temp/badging.txt"
grep -Fx "native-code: 'arm64-v8a'" "$temp/badging.txt"
grep -Fx "minSdkVersion:'32'" "$temp/badging.txt"
if grep -q application-debuggable "$temp/badging.txt"; then exit 1; fi
"$bt/aapt2" dump permissions "$apk" > "$temp/artifact/permissions.txt"
diff -u <(printf '%s\n' android.permission.INTERNET android.permission.RECORD_AUDIO) \
  <(sed -nE "s/^uses-permission: name='([^']+)'.*/\1/p" "$temp/artifact/permissions.txt" | sort)
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$apk" > "$temp/manifest.txt"
grep -E 'android:usesCleartextTraffic\(0x[[:xdigit:]]+\)=false' "$temp/manifest.txt"
grep -E 'android:allowBackup\(0x[[:xdigit:]]+\)=false' "$temp/manifest.txt"
if grep -Eq 'E: (service|receiver|provider|instrumentation) \(' "$temp/manifest.txt"; then exit 1; fi

python3 - "$apk" "$here/zipformer/SHA256SUMS.txt" <<'PY'
from hashlib import sha256
from pathlib import Path
import re
import struct
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as apk:
    libraries = {name for name in apk.namelist() if name.startswith("lib/")}
    expected_libraries = {"libjnidispatch.so", "libvosk.so", "libsherpa-onnx-jni.so", "libonnxruntime.so"}
    assert libraries == {f"lib/arm64-v8a/{name}" for name in expected_libraries}, libraries
    sherpa_arm64 = {
        "libsherpa-onnx-jni.so": "a79ff75fbe1c3813cc239037b458a7828298a90a5b77f5314056508eefdf72bc",
        "libonnxruntime.so": "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533",
    }
    for name, digest in sherpa_arm64.items():
        with apk.open(f"lib/arm64-v8a/{name}") as entry:
            assert sha256(entry.read()).hexdigest() == digest, name
    model = {}
    for line in Path(sys.argv[2]).read_text(encoding="ascii").splitlines():
        digest, name = line.split("  ", 1)
        model[f"assets/ru-zipformer/{name}"] = digest
    assert {name for name in apk.namelist() if name.startswith("assets/ru-zipformer/")} == model.keys()
    for name, digest in model.items():
        with apk.open(name) as entry:
            assert sha256(entry.read()).hexdigest() == digest, name
    for license_name in ("Sherpa-ONNX-Apache-2.0.txt", "ONNX-Runtime-MIT.txt", "ONNX-Runtime-ThirdPartyNotices.txt"):
        assert apk.getinfo(f"assets/licenses/{license_name}").file_size > 0
    assert sha256(apk.read("assets/ru-vosk/am/final.mdl")).hexdigest() == (
        "36d67b53dc90d96ea48097f9e17e7c5937689ad76cb8bed25091317bbaf25919"
    )
    assert "assets/licenses/NOTICE.txt" in apk.namelist()
    assert "assets/licenses/BouncyCastle.txt" in apk.namelist()
    assert "assets/command-library.json" in apk.namelist()
    for name in libraries:
        with apk.open(name) as stream:
            header = stream.read(64)
            assert header[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", header, 18)[0] == 183
            start = struct.unpack_from("<Q", header, 32)[0]
            step, total = struct.unpack_from("<HH", header, 54)
            stream.seek(start)
            segments = stream.read(step * total)
            for index in range(total):
                kind, _, offset, address, _, _, _, align = struct.unpack_from("<IIQQQQQQ", segments, index * step)
                if kind == 1:
                    assert align >= 16384 and offset % 16384 == address % 16384, name
    for name in apk.namelist():
        if name in model:
            continue
        assert Path(name).suffix.lower() not in {
            ".wav", ".pcm", ".ogg", ".mp3", ".flac", ".onnx", ".p12", ".jks", ".keystore", ".sqlite3", ".pem", ".key",
            ".tsv", ".jarlib"
        }, name
        if name.startswith("classes") and name.endswith(".dex"):
            dex = apk.read(name)
            for forbidden in (b"Lorg/drinkless/tdlib/", b"Lcom/desmond/gptwake/", b"OPENAI_API_KEY", b"api.openai.com"):
                assert forbidden not in dex, forbidden
            assert not re.search(rb"sk-(?:proj-|svcacct-)[a-zA-Z0-9_-]{24,}", dex), "Potential OpenAI key"
            assert not re.search(rb"(?<![a-zA-Z0-9_-])sk-[a-zA-Z0-9_-]{36,}", dex), "Potential API key"
PY
(cd "$temp/artifact" && sha256sum "$(basename "$apk")" > SHA256SUMS.txt && sha256sum -c SHA256SUMS.txt)
mkdir -p "$output"
mv "$temp/artifact/"* "$output/"
