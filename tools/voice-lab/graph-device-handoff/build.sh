#!/usr/bin/env bash
# Research build only. The provenance gate for distributing this APK is documented separately.
set -euo pipefail
umask 077
if [[ $# != 4 ]]; then
    echo 'Usage: build.sh NEW_OUT_DIR ORT_ANDROID_ZIP MICROSOFT_ORT_AAR LEGACY_NOTICE_DIR' >&2
    echo '       build.sh --upstream NEW_OUT_DIR MICROSOFT_ORT_AAR MICROSOFT_ORT_NUPKG' >&2
    exit 2
fi
profile=jarvis-sherpa-1.13.4
apk_name=denis-graph-unsigned.apk
if [[ $1 == --upstream ]]; then
    profile=microsoft-maven-1.27.0
    apk_name=denis-graph-upstream-unsigned.apk
    out=$2
    headers_aar=$3
    nuget=$4
else
    out=$1
    ort_zip=$2
    headers_aar=$3
    notices=$4
fi
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
java=${JAVA_HOME:?Set JAVA_HOME to a JDK 17+ installation}
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}
ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK r28c}
android_jar=${ANDROID_JAR:-"$sdk/platforms/android-37.0/android.jar"}
tools=${ANDROID_BUILD_TOOLS:-"$sdk/build-tools/37.0.0"}
cxx="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android32-clang++"
runtime="$repo/app/src/main/jniLibs/arm64-v8a/libonnxruntime.so"
ort_entry=jni/arm64-v8a/libonnxruntime.so
ort_sha=994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533
export JAVA_HOME LC_ALL=C TZ=UTC SOURCE_DATE_EPOCH=315532800

verify() {
    local digest
    digest="$(sha256sum "$1" | cut -d ' ' -f 1)"
    [[ "$digest" == "$2" ]] || { echo "Hash mismatch: $(basename "$1")" >&2; exit 1; }
}

grep -Eq 'Pkg.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358[[:space:]]*$' "$ndk/source.properties"
verify "$headers_aar" 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb
verify "$ndk/NOTICE.toolchain" 789714a9076571c580cf531bdcebec776a4d889c12c3c1108adafc6e4338710a
if [[ $profile == jarvis-sherpa-1.13.4 ]]; then
    verify "$ort_zip" a78f303a26b5e75c84c8b2a97fa2ddb400b2d1b5e069bec19aa229ccd3597fdb
    verify "$runtime" "$ort_sha"
    [[ "$(unzip -p "$ort_zip" "$ort_entry" | sha256sum | cut -d ' ' -f 1)" == "$ort_sha" ]]
    verify "$notices/LICENSE" 2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c
    verify "$notices/ThirdPartyNotices.txt" 0e07b95f3a8d6230037707c5c4a2b554d12c4cb67369669ac255635528ffcee2
fi

mkdir "$out"
out="$(realpath "$out")"
mkdir -p "$out"/{classes,apk/lib/arm64-v8a,apk/assets/notices,tmp}
export TMPDIR="$out/tmp"
unzip -oq "$headers_aar" 'headers/*' -d "$out"
manifest="$here/android/AndroidManifest.xml"
if [[ $profile == microsoft-maven-1.27.0 ]]; then
    python3 -B "$here/upstream_inputs.py" "$headers_aar" "$nuget" --stage "$out/apk" > "$out/upstream-provenance.json"
    sed -e 's/package="io.jarvis.c63graphlab"/package="io.jarvis.c63graphlab.upstream"/' \
        -e 's/label="JARVIS Denis Graph Lab"/label="JARVIS Denis Graph Lab (Microsoft ORT)"/' \
        -e 's/name="\.LabActivity"/name="io.jarvis.c63graphlab.LabActivity"/' \
        -e 's/name="\.ProbeWorker"/name="io.jarvis.c63graphlab.ProbeWorker"/' \
        "$manifest" > "$out/AndroidManifest.xml"
    manifest="$out/AndroidManifest.xml"
else
    cp "$runtime" "$out/apk/lib/arm64-v8a/"
    cp "$notices/LICENSE" "$out/apk/assets/notices/ONNXRuntime-LICENSE.txt"
    cp "$notices/ThirdPartyNotices.txt" "$out/apk/assets/notices/ONNXRuntime-ThirdPartyNotices.txt"
fi
packaged_runtime="$out/apk/lib/arm64-v8a/libonnxruntime.so"
profile_sha="$(sha256sum "$packaged_runtime" | cut -d ' ' -f 1)"
profile_size="$(stat -c '%s' "$packaged_runtime")"
cat > "$out/RuntimeProfile.java" <<JAVA
package io.jarvis.c63graphlab;

final class RuntimeProfile {
    static final String NAME = "$profile";
    static final String SHA256 = "$profile_sha";
    static final Inputs.Pin ORT = new Inputs.Pin($profile_size, SHA256);
    private RuntimeProfile() {}
}
JAVA
cp "$ndk/NOTICE.toolchain" "$out/apk/assets/notices/AndroidNDK-NOTICE.toolchain.txt"

"$cxx" -std=c++17 -O2 -Wall -Wextra -Werror -fPIC -shared -pthread -static-libstdc++ \
    -Wl,-z,max-page-size=16384 -Wl,--no-undefined -I"$out/headers" -I"$here/native" \
    "$here/native/graph_jni.cpp" -ldl -o "$out/apk/lib/arm64-v8a/libc63graph.so"
"$java/bin/javac" --release 8 -Xlint:-options -encoding UTF-8 -classpath "$android_jar" -d "$out/classes" "$here"/android/*.java "$out/RuntimeProfile.java"
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0 | sort -z)
"$tools/d8" --release --lib "$android_jar" --min-api 32 --output "$out/apk" "${classes[@]}"
"$tools/aapt2" link -I "$android_jar" --manifest "$manifest" -o "$out/raw-unsigned.apk"
python3 - "$out" <<'PY'
# Stable timestamps and ordering. zipalign handles the offsets for uncompressed libraries.
import sys
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo

root = Path(sys.argv[1])
with ZipFile(root / "raw-unsigned.apk", "a") as archive:
    for item in sorted((root / "apk").rglob("*")):
        if item.is_file():
            key = item.relative_to(root / "apk").as_posix()
            entry = ZipInfo(key)
            entry.compress_type = ZIP_STORED if key.startswith("lib/") else ZIP_DEFLATED
            archive.writestr(entry, item.read_bytes())
PY
"$tools/zipalign" -P 16 -f 4 "$out/raw-unsigned.apk" "$out/$apk_name"
"$tools/zipalign" -c -P 16 4 "$out/$apk_name"
"$tools/aapt2" dump badging "$out/$apk_name" > "$out/badging.txt"
"$tools/aapt2" dump permissions "$out/$apk_name" > "$out/permissions.txt"
"$tools/aapt2" dump xmltree "$out/$apk_name" --file AndroidManifest.xml > "$out/manifest.txt"
python3 -B "$here/test/check_apk.py" "$out" "$profile"
if "$tools/apksigner" verify "$out/$apk_name" > "$out/signature.txt" 2>&1; then
    echo 'Unexpected signature' >&2
    exit 1
fi
grep -Fq 'DOES NOT VERIFY' "$out/signature.txt"
(cd "$out" && sha256sum "$apk_name" apk/lib/arm64-v8a/*.so > SHA256SUMS.txt)
cat "$out/SHA256SUMS.txt"
