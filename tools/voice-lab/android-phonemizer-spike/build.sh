#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $# == 5 || $# == 6 ]] || { echo "Usage: build.sh host|android NEW_BUILD_DIR DENIS_CONFIG ESPEAK_TAR SONIC_TAR [ORT_AAR]" >&2; exit 2; }
mode=$1
out=$2
config=$3
espeak=$4
sonic=$5
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
cmake=${CMAKE:-cmake}
python=${PYTHON:-python3}
java=${JAVA_HOME:?Set JAVA_HOME to a JDK 17+ installation}

verify() {
    local digest
    digest="$(sha256sum "$1" | cut -d ' ' -f 1)"
    [[ "$digest" == "$2" ]] || { echo "Hash mismatch: $(basename "$1")" >&2; exit 1; }
}

verify "$espeak" 7d8ebd78201923a443245362a928999977d1721c3eeba596eafc6ea8db7e243c
verify "$sonic" 715827b5a39b79e56e44397d7b845910df996d4cca74777b3b61629b1ddc98c1
compile_data=ON
platform=()
case "$mode" in
    host) cxx=${CXX:-g++} ;;
    android)
        aar=${6:?Supply the pinned ORT AAR for its headers}
        ndk=${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}
        sdk=${ANDROID_HOME:?Set ANDROID_HOME to Android SDK}
        android_jar=${ANDROID_JAR:-"$sdk/platforms/android-37.0/android.jar"}
        android_tools=${ANDROID_BUILD_TOOLS:-"$sdk/build-tools/37.0.0"}
        grep -Eq 'Pkg.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358[[:space:]]*$' "$ndk/source.properties"
        cxx="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android32-clang++"
        packaged_ort="$repo/app/src/main/jniLibs/arm64-v8a/libonnxruntime.so"
        verify "$aar" 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb
        verify "$packaged_ort" 994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533
        compile_data=OFF
        platform=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake"
            -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-32)
        ;;
    *) echo "Unknown mode: $mode" >&2; exit 2 ;;
esac
mkdir "$out"
out="$(realpath "$out")"
export TMPDIR="$out/tmp"
mkdir "$out"/{src,sonic,classes,tmp}
tar -xf "$espeak" --strip-components=1 -C "$out/src"
tar -xf "$sonic" --strip-components=1 -C "$out/sonic"
"$python" "$here/prepare.py" "$config" "$out/generated"
"$cmake" -S "$out/src" -B "$out/espeak" -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.8 \
    -DBUILD_SHARED_LIBS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DENABLE_TESTS=OFF -DUSE_ASYNC=OFF \
    -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF \
    -DEXTRA_ru=ON -DEXTRA_cmn=ON -DCOMPILE_INTONATIONS="$compile_data" \
    -DFETCHCONTENT_SOURCE_DIR_SONIC-GIT="$out/sonic" "${platform[@]}"
native=(-std=c++17 -O2 -Wall -Wextra -Werror -fPIC -shared -pthread -I"$out/src/src/include")
libs=("$out/espeak/src/libespeak-ng/libespeak-ng.a" "$out/espeak/src/ucd-tools/libucd.a")
sources=("$out/generated/Corpus.java" "$here/java/Frontend.java" "$here/java/Digests.java")
if [[ "$mode" == host ]]; then
    "$cmake" --build "$out/espeak" --parallel "${JOBS:-3}"
    "$cxx" "${native[@]}" -I"$java/include" -I"$java/include/linux" \
        "$here/native/frontend.cpp" "${libs[@]}" -lm -o "$out/libc63probe.so"
    "$java/bin/javac" --release 8 -d "$out/classes" "${sources[@]}" "$here/test/FrontendTest.java"
    "$java/bin/java" -Djava.library.path="$out" -cp "$out/classes" io.jarvis.c63phonemizer.FrontendTest \
        "$out/generated/assets/espeak-ng-data" "$out/espeak/espeak-ng-data" | tee "$out/host-checks.jsonl"
    exit
fi

"$cmake" --build "$out/espeak" --target espeak-ng --parallel "${JOBS:-3}"
mkdir -p "$out/apk/lib/arm64-v8a"
unzip -oq "$aar" 'headers/*' -d "$out"
"$cxx" "${native[@]}" -static-libstdc++ -Wl,-z,max-page-size=16384 -I"$out/headers" -I"$out/generated" \
    "$here/native/frontend.cpp" "$here/native/graph.cpp" "${libs[@]}" -ldl -lm -o "$out/apk/lib/arm64-v8a/libc63probe.so"
cp "$packaged_ort" "$out/apk/lib/arm64-v8a/"
"$java/bin/javac" --release 8 -classpath "$android_jar" -d "$out/classes" "${sources[@]}" "$here"/android/*.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
JAVA_HOME="$java" "$android_tools/d8" --release --lib "$android_jar" --min-api 32 --output "$out/apk" "${classes[@]}"
# Package the pinned asset tree without aapt2 directory filtering.
"$android_tools/aapt2" link -I "$android_jar" --manifest "$here/android/AndroidManifest.xml" -o "$out/raw-unsigned.apk"
cp -a "$out/generated/assets" "$out/apk/"
(cd "$out/apk" && zip -q -0 "$out/raw-unsigned.apk" classes.dex lib/arm64-v8a/*.so &&
    zip -q -r "$out/raw-unsigned.apk" assets)
"$android_tools/zipalign" -P 16 -f 4 "$out/raw-unsigned.apk" "$out/c63-probe-unsigned.apk"
"$android_tools/zipalign" -c -P 16 4 "$out/c63-probe-unsigned.apk"
"$android_tools/aapt2" dump badging "$out/c63-probe-unsigned.apk" >"$out/badging.txt"
"$android_tools/aapt2" dump permissions "$out/c63-probe-unsigned.apk" >"$out/permissions.txt"
"$python" "$here/test/check_apk.py" "$out/c63-probe-unsigned.apk" "$out/generated/assets" "$out/permissions.txt"
printf '%s\n' "$out/c63-probe-unsigned.apk"
