#!/usr/bin/env bash
set -euo pipefail
umask 077
mode=${1:?usage: build.sh host|arm64 AAR FIXTURES.INC BUILD_DIR}
aar=${2:?}
fixtures=${3:?}
out=${4:?}
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"

verify() {
    local actual
    actual="$(sha256sum "$1" | cut -d ' ' -f 1)"
    [[ "$actual" == "$2" ]] || { printf '%s\n' "Unexpected hash for $(basename "$1")" >&2; exit 1; }
}

verify "$aar" 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb
verify "$fixtures" 04be2e17c4ed67e72c18c075bde8eba20afd44d26994d656800035c4cd358700
packaged_ort="$repo/app/src/main/jniLibs/arm64-v8a/libonnxruntime.so"
verify "$packaged_ort" 994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533

flags=()
case "$mode" in
    host) cxx=${CXX:-g++} ;;
    arm64)
        ndk=${ANDROID_NDK_HOME:?Point to Android NDK r28c}
        grep -Eq 'Pkg.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358[[:space:]]*$' "$ndk/source.properties"
        cxx="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android32-clang++"
        flags=(-static-libstdc++ -Wl,-z,max-page-size=16384)
        ;;
    *) printf 'Unknown platform: %s\n' "$mode" >&2; exit 1 ;;
esac

mkdir -p "$out"
unzip -oq "$aar" 'headers/*' -d "$out"
cp "$fixtures" "$out/fixtures.inc"
includes=(-I"$out/headers" -I"$out")
"$cxx" -std=c++17 -O2 -Wall -Wextra -Werror -pthread "${flags[@]}" "${includes[@]}" "$here/probe.cpp" -ldl -o "$out/probe-$mode"
