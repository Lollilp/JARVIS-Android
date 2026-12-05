#!/usr/bin/env bash
# Sign the release target and its instrumentation APK with one disposable key.
set -euo pipefail
app=${1:?Usage: package-benchmark.sh app.apk androidTest.apk output-directory}
instrumentation=${2:?Missing instrumentation APK}
output=${3:?Missing output directory}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}
bt="$sdk/build-tools/37.0.0"
app_id=com.desmond.gptwake.jarvis24tdlibbeta505
name=JARVIS-Beta5.0.5-Voice-Benchmark
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
umask 077
export BENCHMARK_KEY_PASSWORD="$(openssl rand -hex 24)"
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$tmp/test.p12" \
  -storepass:env BENCHMARK_KEY_PASSWORD -alias benchmark -keyalg RSA -keysize 3072 \
  -validity 3650 -dname 'CN=JARVIS Voice Benchmark Test'

sign() {
  local source=$1 stem=$2 directory=$3
  mkdir -p "$directory"
  "$bt/zipalign" -P 16 -f 4 "$source" "$tmp/aligned-$stem.apk"
  "$bt/apksigner" sign --ks "$tmp/test.p12" --ks-key-alias benchmark \
    --ks-pass env:BENCHMARK_KEY_PASSWORD --v4-signing-enabled false \
    --out "$directory/$stem.apk" "$tmp/aligned-$stem.apk"
  rm -f "$tmp/aligned-$stem.apk"
  "$bt/apksigner" verify --verbose --print-certs "$directory/$stem.apk" > "$directory/signature.txt"
  "$bt/zipalign" -c -P 16 4 "$directory/$stem.apk"
  (cd "$directory" && sha256sum "$stem.apk" > SHA256SUMS.txt && sha256sum -c SHA256SUMS.txt)
}

sign "$app" "$name" "$tmp/application"
sign "$instrumentation" "$name-Instrumentation" "$tmp/instrumentation"
unset BENCHMARK_KEY_PASSWORD
user_apk="$tmp/application/$name.apk"
test_apk="$tmp/instrumentation/$name-Instrumentation.apk"
"$bt/aapt2" dump badging "$user_apk" > "$tmp/application/package.txt"
"$bt/aapt2" dump badging "$test_apk" > "$tmp/instrumentation/package.txt"
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$user_apk" > "$tmp/application/manifest.txt"
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$test_apk" > "$tmp/instrumentation/manifest.txt"
grep -F "package: name='$app_id' versionCode='44' versionName='2.4-tdlib-beta5.0.5-voice-benchmark'" \
  "$tmp/application/package.txt"
grep -Fx "native-code: 'arm64-v8a'" "$tmp/application/package.txt"
grep -F "package: name='$app_id.test'" "$tmp/instrumentation/package.txt"
grep -F 'E: instrumentation (' "$tmp/instrumentation/manifest.txt"
grep -E 'android:name\(0x[[:xdigit:]]+\)="androidx\.test\.runner\.AndroidJUnitRunner"' \
  "$tmp/instrumentation/manifest.txt"
grep -F ":targetPackage(0x01010021)=\"$app_id\"" "$tmp/instrumentation/manifest.txt"
grep -E 'android:allowBackup\(0x[[:xdigit:]]+\)=false' "$tmp/application/manifest.txt"
if grep -F 'application-debuggable' "$tmp/application/package.txt" ||
   grep -F 'E: instrumentation (' "$tmp/application/manifest.txt"; then
  exit 1
fi
for type in application instrumentation; do
  grep -Fxq 'Number of signers: 1' "$tmp/$type/signature.txt"
  sed -nE 's/^.*certificate SHA-256 digest: ([0-9a-f]{64})$/\1/p' \
    "$tmp/$type/signature.txt" | LC_ALL=C sort -u > "$tmp/cert-$type"
  test "$(wc -l < "$tmp/cert-$type")" -eq 1
done
cmp "$tmp/cert-application" "$tmp/cert-instrumentation"

"$bt/aapt2" dump permissions "$user_apk" > "$tmp/application/permissions.txt"
# Exact allowlist from the signed Beta 5.0.4, with the new package-scoped internal permission.
sed -nE "s/^uses-permission: name='([^']+)'.*/\1/p" "$tmp/application/permissions.txt" | LC_ALL=C sort > "$tmp/permissions"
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
$app_id.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
PERMISSIONS
diff -u "$tmp/expected-permissions" "$tmp/permissions"
python3 - "$user_apk" "$test_apk" <<'PY'
import hashlib
import json
import sys
from zipfile import ZipFile

manifest_path = "assets/manifest.json"
benchmark_splits = ("tuning", "holdout", "p2-control")
with ZipFile(sys.argv[1]) as app, ZipFile(sys.argv[2]) as test:
    manifest = test.read(manifest_path)
    spec = json.loads(manifest)
    assert set(spec["splits"]) == set(benchmark_splits)
    assert manifest_path not in app.namelist()
    assert not any(name.startswith(tuple(f"assets/{split}/" for split in benchmark_splits))
                   for name in app.namelist())
    for name in app.namelist():
        if name.startswith("classes") and name.endswith(".dex"):
            dex = app.read(name)
            assert b"Lcom/desmond/gptwake/NativeRussianStabilityTest;" not in dex
            assert b"Lcom/desmond/gptwake/RussianGateOracle;" not in dex
    assert not any(name.startswith("lib/") and not name.startswith("lib/arm64-v8a/")
                   for name in app.namelist())
    for name in ("libvosk.so", "libtdjsonjava.so", "libsherpa-onnx-jni.so"):
        assert f"lib/arm64-v8a/{name}" in app.namelist(), name
    for name in ("am/final.mdl", "graph/HCLr.fst"):
        assert f"assets/ru-vosk/{name}" in app.namelist(), name
    for name in ("sir.pcm", "m6.pcm", "sender_unknown.pcm"):
        assert f"assets/inbox-voice/{name}" in app.namelist(), name
    for rows in spec["splits"].values():
        assert len(rows) == 100
        for row in rows:
            name = f"assets/{row['file']}"
            assert hashlib.sha256(test.read(name)).hexdigest() == row["sha256"], name
    print(f"300 instrumentation-only WAV, corpus manifest SHA-256 {hashlib.sha256(manifest).hexdigest()}")
PY
mkdir -p "$output"
mv "$tmp/application" "$tmp/instrumentation" "$output/"
