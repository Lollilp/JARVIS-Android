#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/app/build/generated/tdlib"
work="${RUNNER_TEMP:-/tmp}/jarvis-tdlib-build"
sdk="${ANDROID_HOME:?Android SDK required}"
ndk=28.2.13676358
td=d18edaa2992e9caf2968d44b5fb8bec52ebd1e66
ssl=286ddeaac037533bbdce65b3c689e3f7ffebf0f6
mkdir -p "$work"
git init "$work/td"
git -C "$work/td" fetch --depth 1 https://github.com/tdlib/td.git "$td"
git -C "$work/td" checkout --detach FETCH_HEAD
test "$(git -C "$work/td" rev-parse HEAD)" = "$td"
git init "$work/openssl-src"
git -C "$work/openssl-src" fetch --depth 1 https://github.com/openssl/openssl.git "$ssl"
git -C "$work/openssl-src" checkout --detach FETCH_HEAD
test "$(git -C "$work/openssl-src" rev-parse HEAD)" = "$ssl"
export ANDROID_NDK_ROOT="$sdk/ndk/$ndk"
export ANDROID_NDK_HOME="$ANDROID_NDK_ROOT"
export PATH="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
export CMAKE_BUILD_PARALLEL_LEVEL=2
(
 cd "$work/openssl-src"
 ./Configure android-arm64 no-shared no-tests -D__ANDROID_API__=32
 make -j2 build_libs
 mkdir -p "$work/openssl/arm64-v8a/lib"
 cp libcrypto.a libssl.a "$work/openssl/arm64-v8a/lib/"
 cp -r include "$work/openssl/arm64-v8a/"
)
(
 cd "$work/td/example/android"
 # Use the official build script; avoid packaging enormous unused debug archives.
 sed -i '/^echo "Compressing\.\.\."/,$d' build-tdlib.sh
 bash build-tdlib.sh "$sdk" "$ndk" "$work/openssl" c++_static JSONJava 32 arm64-v8a
 mkdir -p "$out/java/org/drinkless/tdlib" "$out/jniLibs/arm64-v8a" "$out/assets/tdlib-licenses"
 cp tdlib/java/org/drinkless/tdlib/JsonClient.java "$out/java/org/drinkless/tdlib/"
 cp tdlib/libs/arm64-v8a/libtdjsonjava.so "$out/jniLibs/arm64-v8a/"
 llvm-readelf -lW "$out/jniLibs/arm64-v8a/libtdjsonjava.so" | awk '$1 == "LOAD" { n++; if ($NF !~ /^0x(4000|8000|10000|20000|40000|80000|100000|200000)$/) bad=1 } END { exit (!n || bad) }'
 cp "$work/td/LICENSE_1_0.txt" "$out/assets/tdlib-licenses/TDLib.txt"
 cp "$work/openssl-src/LICENSE.txt" "$out/assets/tdlib-licenses/OpenSSL.txt"
)
printf 'TDLib %s\nOpenSSL %s\nNDK %s\n' "$td" "$ssl" "$ndk" > "$root/tdlib-build-info.txt"
sha256sum "$out/jniLibs/arm64-v8a/libtdjsonjava.so" >> "$root/tdlib-build-info.txt"
