#!/usr/bin/env bash
# Sign only the isolated lab APK with one ephemeral CI certificate and audit the package.
set -euo pipefail
source_apk=${1:?Usage: package-lab.sh unsigned.apk output-directory}
output=${2:?Missing output directory}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}
bt="$sdk/build-tools/37.0.0"
here="$(cd "$(dirname "$0")" && pwd)"
app_id=com.desmond.voicecore.lab
stem=JARVIS-Voice-Core-Lab-0.1-arm64
temp_dir="$(mktemp -d)"
trap 'rm -rf "$temp_dir"' EXIT
umask 077
export LAB_SIGN_PASSWORD="$(openssl rand -hex 24)"
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$temp_dir/lab.p12" \
  -storepass:env LAB_SIGN_PASSWORD -alias voice-core-lab -keyalg RSA -keysize 3072 \
  -validity 3650 -dname 'CN=JARVIS Voice Core Lab Test'
mkdir -p "$temp_dir/artifact"
release="$temp_dir/artifact/$stem.apk"
"$bt/zipalign" -P 16 -f 4 "$source_apk" "$release"
"$bt/apksigner" sign --ks "$temp_dir/lab.p12" --ks-key-alias voice-core-lab \
  --ks-pass env:LAB_SIGN_PASSWORD --v4-signing-enabled false "$release"
unset LAB_SIGN_PASSWORD
"$bt/apksigner" verify --verbose --print-certs "$release" > "$temp_dir/artifact/signature.txt"
"$bt/zipalign" -c -P 16 4 "$release"
"$bt/aapt2" dump badging "$release" > "$temp_dir/badging"
grep -F "package: name='$app_id' versionCode='1' versionName='0.1'" "$temp_dir/badging"
grep -Fx "native-code: 'arm64-v8a'" "$temp_dir/badging"
grep -Fx "minSdkVersion:'32'" "$temp_dir/badging"
"$bt/aapt2" dump permissions "$release" | tee "$temp_dir/artifact/permissions.txt"
test "$(sed -nE "s/^uses-permission: name='([^']+)'.*/\1/p" "$temp_dir/artifact/permissions.txt")" = "android.permission.RECORD_AUDIO"
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$release" > "$temp_dir/manifest"
grep -E 'android:allowBackup\(0x[[:xdigit:]]+\)=false' "$temp_dir/manifest"
if grep -q 'application-debuggable' "$temp_dir/badging" ||
   grep -Eq 'E: (service|receiver|provider|instrumentation) \(' "$temp_dir/manifest"; then
  echo 'Unexpected debug, test or background component in the lab' >&2
  exit 1
fi
python3 - "$release" "$here/frozen" <<'PY'
import hashlib
from pathlib import Path
import sys
from zipfile import ZipFile

apk, frozen = map(Path, sys.argv[1:])
with ZipFile(apk) as contents:
    names = contents.namelist()
    assert not any(Path(name).suffix.lower() in {".wav", ".pcm", ".ogg", ".mp3", ".flac", ".p12", ".keystore", ".jks"}
                   for name in names)
    assert {name.split("/")[1] for name in names if name.startswith("lib/")} == {"arm64-v8a"}
    for library in ("libvosk.so", "libonnxruntime.so", "libsherpa-onnx-jni.so"):
        assert f"lib/arm64-v8a/{library}" in names, library
    assert not any("tdjson" in name for name in names)
    for file in ("greeting-grammar.json", "jarvis-templates.bin"):
        assert contents.read(f"assets/{file}") == (frozen / file).read_bytes()
    assert hashlib.sha256(contents.read("assets/silero_vad.onnx")).hexdigest() == "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
    for file in ("NOTICE.txt", "Apache-2.0.txt", "JNA.txt", "Silero-VAD-v4-MIT.txt",
                 "ONNX-Runtime-MIT.txt", "ONNX-Runtime-ThirdPartyNotices.txt"):
        assert f"assets/licenses/{file}" in names, file
    for name in names:
        if name.startswith("classes") and name.endswith(".dex"):
            dex = contents.read(name)
            for banned in (b"Lcom/desmond/gptwake/WakeController;", b"Lcom/desmond/gptwake/TdAuthorization;",
                           b"Lorg/drinkless/tdlib/"):
                assert banned not in dex, banned
PY
(cd "$temp_dir/artifact" && sha256sum "$stem.apk" > SHA256SUMS.txt && sha256sum -c SHA256SUMS.txt)
mkdir -p "$output"
mv "$temp_dir/artifact/"* "$output/"
