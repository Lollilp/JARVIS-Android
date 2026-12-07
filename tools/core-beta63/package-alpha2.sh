#!/usr/bin/env bash
set -euo pipefail
umask 077
apk=${1:?Usage: package-apk.sh unsigned.apk output-directory}
out=${2:?Missing output directory}
bt="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}/build-tools/37.0.0"
pin="$(cat "$(dirname "$0")/../communications-beta6/signing-certificate.sha256")"
[[ "$pin" =~ ^[0-9a-f]{64}$ ]]
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
if [[ -n ${COMMS_BETA6_SIGNING_P12_FILE:-} && -n ${COMMS_BETA6_SIGNING_PASSWORD_FILE:-} ]]; then
  keystore=$COMMS_BETA6_SIGNING_P12_FILE
  passwd=$COMMS_BETA6_SIGNING_PASSWORD_FILE
else
  if [[ -z ${COMMS_BETA6_SIGNING_P12_BASE64:-} || -z ${COMMS_BETA6_SIGNING_PASSWORD:-} ]]; then
    printf '%s\n' 'Permanent Communications Beta 6 signing credentials are required.' >&2
    exit 1
  fi
  keystore="$tmp/key.p12"
  passwd="$tmp/password"
  printf '%s' "$COMMS_BETA6_SIGNING_P12_BASE64" | base64 -d > "$keystore"
  printf '%s\n' "$COMMS_BETA6_SIGNING_PASSWORD" > "$passwd"
  unset COMMS_BETA6_SIGNING_P12_BASE64 COMMS_BETA6_SIGNING_PASSWORD
fi
[[ -s "$keystore" && -s "$passwd" ]]
"$bt/zipalign" -P 16 -f 4 "$apk" "$tmp/aligned.apk"
name=JARVIS-Core-Beta-6.3-Alpha2-arm64.apk
mkdir "$tmp/artifact"
signed="$tmp/artifact/$name"
"$bt/apksigner" sign --ks "$keystore" --ks-key-alias communications-beta6 \
  --ks-pass "file:$passwd" --v4-signing-enabled false --out "$signed" "$tmp/aligned.apk" </dev/null
"$bt/apksigner" verify --verbose --print-certs "$signed" > "$tmp/artifact/signature.txt"
grep -Fx 'Number of signers: 1' "$tmp/artifact/signature.txt"
grep -F 'Verified using v3 scheme (APK Signature Scheme v3): true' "$tmp/artifact/signature.txt"
actual="$(sed -nE 's/^.*certificate SHA-256 digest: ([0-9a-f]{64})$/\1/p' "$tmp/artifact/signature.txt")"
[[ "$actual" = "$pin" ]] || { printf '%s\n' 'Unexpected Communications Beta 6 signer.' >&2; exit 1; }
"$bt/zipalign" -c -P 16 4 "$signed"
"$bt/aapt2" dump badging "$signed" > "$tmp/badging"
id=com.desmond.gptwake.jarvis24corebeta63alpha2
grep -F "package: name='$id' versionCode='49' versionName='2.4-core-beta6.3-alpha2'" "$tmp/badging"
grep -Fx "native-code: 'arm64-v8a'" "$tmp/badging"
grep -Fx "application-label:'JARVIS Core 6.3 Alpha2'" "$tmp/badging"
if grep -q '^application-debuggable' "$tmp/badging"; then exit 1; fi
"$bt/aapt2" dump permissions "$signed" > "$tmp/artifact/permissions.txt"
sed -nE "s/^uses-permission: name='([^']+)'.*/\1/p" "$tmp/artifact/permissions.txt" | LC_ALL=C sort > "$tmp/permissions"
cat > "$tmp/expected-permissions" <<PERMISSIONS
android.permission.FLASHLIGHT
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_MICROPHONE
android.permission.INTERNET
android.permission.MODIFY_AUDIO_SETTINGS
android.permission.POST_NOTIFICATIONS
android.permission.RECORD_AUDIO
android.permission.SYSTEM_ALERT_WINDOW
android.permission.WAKE_LOCK
android.permission.WRITE_SETTINGS
com.android.alarm.permission.SET_ALARM
$id.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
PERMISSIONS
diff -u "$tmp/expected-permissions" "$tmp/permissions"
python3 - "$signed" <<'PY'
from hashlib import sha256
from pathlib import PurePosixPath
from zipfile import ZipFile
import re
import struct
import sys

with ZipFile(sys.argv[1]) as apk:
    names = apk.namelist()
    assert "assets/manifest.json" not in names
    assert not any("denis_" in name.lower() or "ru_ru-denis" in name.lower() for name in names), "Research voice must not be distributed"
    assert not any(name.startswith(("assets/tuning/", "assets/holdout/", "assets/p2-control/")) for name in names)
    assert "assets/ru-vosk/am/final.mdl" in names and "assets/ru-vosk/graph/HCLr.fst" in names
    assert "assets/inbox-voice/m6.pcm" in names
    assert sha256(apk.read("assets/hybrid-core/library-v7.jarlib")).hexdigest() == (
        "82ee5cd099126d3b4b77c00f9cfa15cacc652cf300f89ad3c6bc783a84384ee5"
    )
    assert sha256(apk.read("lib/arm64-v8a/libonnxruntime.so")).hexdigest() == (
        "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533"
    ), "Production ORT must remain byte-identical"
    libraries = [name for name in names if name.startswith("lib/")]
    assert all(name.startswith("lib/arm64-v8a/") for name in libraries)
    assert set(["lib/arm64-v8a/libtdjsonjava.so", "lib/arm64-v8a/libvosk.so", "lib/arm64-v8a/libsherpa-onnx-jni.so"]) <= set(libraries)
    for name in libraries:
        with apk.open(name) as stream:
            header = stream.read(64)
            assert header[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", header, 18)[0] == 183, name
            start = struct.unpack_from("<Q", header, 32)[0]
            step, total = struct.unpack_from("<HH", header, 54)
            stream.seek(start)
            segments = stream.read(step * total)
            for index in range(total):
                kind, _, offset, address, _, _, _, align = struct.unpack_from("<IIQQQQQQ", segments, index * step)
                if kind == 1:
                    assert align >= 16384 and offset % 16384 == address % 16384, name
    for name in names:
        assert PurePosixPath(name).suffix.lower() not in {".p12", ".jks", ".keystore", ".key", ".pem"}
        if name.startswith("classes") and name.endswith(".dex"):
            dex = apk.read(name)
            for marker in (b"Lcom/desmond/cloudcore/", b"OPENAI_API_KEY", b"api.openai.com", b"Lcom/desmond/gptwake/NativeRussianStabilityTest;"):
                assert marker not in dex, marker
            assert not re.search(rb"sk-(?:proj-|svcacct-)[a-zA-Z0-9_-]{24,}", dex)
PY
(cd "$tmp/artifact" && sha256sum "$name" > SHA256SUMS.txt && sha256sum -c SHA256SUMS.txt)
mkdir -p "$out"
cp "$tmp/artifact/"* "$out/"
printf 'Verified certificate %s\n' "$actual"
