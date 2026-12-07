#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $# == 3 || $# == 6 ]] || { echo 'Usage: host.sh NEW_OUT_DIR ORG_JSON_JAR DENIS_CONFIG [MICROSOFT_ORT_AAR LINUX_ORT DENIS_ONNX]' >&2; exit 2; }
out=$1
json=$2
config=$3
here="$(cd "$(dirname "$0")" && pwd)"
java=${JAVA_HOME:?Set JAVA_HOME to a JDK}
verify() {
    local actual
    actual="$(sha256sum "$1" | cut -d ' ' -f 1)"
    [[ "$actual" == "$2" ]] || { echo "Hash mismatch: $(basename "$1")" >&2; exit 1; }
}
verify "$json" 3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed
mkdir "$out"
"$java/bin/javac" -encoding UTF-8 -cp "$json" -d "$out" "$here/GraphLabTest.java" \
    "$here/../android/"{Inputs,OperationGate,GraphInput,NativeProbe}.java
native=()
if [[ $# == 6 ]]; then
    verify "$4" 077dec5e2d821234c7dc0aba584bec8f999854b546c754cab93a90741c56fbeb
    verify "$5" b5c9d4f124d24707f514dad926dc181820807178855df1c528e3addb2dd0e6f7
    verify "$6" 879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841
    unzip -oq "$4" 'headers/*' -d "$out"
    "${CXX:-g++}" -std=c++17 -O2 -Wall -Wextra -Werror -shared -fPIC -pthread \
        -I"$java/include" -I"$java/include/linux" -I"$out/headers" -I"$here/../native" \
        "$here/native_smoke.cpp" -ldl -o "$out/libc63graph.so"
    native=("$5" "$6")
fi
"$java/bin/java" -Djava.library.path="$out" -cp "$out:$json" io.jarvis.c63graphlab.GraphLabTest "$out" "$config" "${native[@]}"
