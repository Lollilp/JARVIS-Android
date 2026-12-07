#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $# == 5 && "$1" == --listening-stopped ]] || {
    echo 'Usage: device-graph.sh --listening-stopped SERIAL PROBE-ARM64 ORT_SO DENIS_ONNX' >&2
    exit 2
}
adb=("${ADB:-adb}" -s "$2")
probe=$3
runtime=$4
model=$5
ort_sha=994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533
model_sha=879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841
digest() { sha256sum "$1" | cut -d ' ' -f 1; }
die() { printf '%s\n' "$1" >&2; exit 1; }

[[ "$("${adb[@]}" get-state)" == device ]] || die 'Device missing or not authorized'
abi="$("${adb[@]}" shell getprop ro.product.cpu.abilist64 | tr -d '\r\n')"
[[ ",$abi," == *,arm64-v8a,* ]] || die 'ARM64 ABI required'
api="$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r\n')"
[[ "$api" =~ ^[0-9]+$ && "$api" -ge 32 ]] || die 'Android API 32 or newer required'
mem="$("${adb[@]}" shell cat /proc/meminfo | awk '$1 == "MemAvailable:" {print $2}')"
[[ "$mem" =~ ^[0-9]+$ && "$mem" -ge 393216 ]] || die 'At least 384 MiB available RAM required'
disk="$("${adb[@]}" shell df -k /data/local/tmp | awk 'END {print $4}')"
[[ "$disk" =~ ^[0-9]+$ && "$disk" -ge 131072 ]] || die 'At least 128 MiB free staging space required'
[[ "$(stat -c %s "$model")" == 63221984 && "$(digest "$model")" == "$model_sha" ]] || die 'Wrong Denis model'
[[ "$(digest "$runtime")" == "$ort_sha" ]] || die 'Wrong ONNX Runtime'
readelf -h "$probe" | awk '/Machine:/ && /AArch64/ {ok=1} END {exit !ok}' || die 'Probe must be the locally built ARM64 ELF'
probe_sha="$(digest "$probe")"

remote="$("${adb[@]}" shell mktemp -d /data/local/tmp/jarvis-c63.XXXXXXXX | tr -d '\r\n')"
[[ "$remote" =~ ^/data/local/tmp/jarvis-c63\.[A-Za-z0-9]+$ ]] || die 'Unexpected remote staging directory'
cleanup() {
    # Kill only this probe, identified by its exact unique argv[0].
    if ! "${adb[@]}" shell -T sh -s "$remote" <<'REMOTE'
root=$1
if [ -f "$root/pid" ]; then
    pid=$(cat "$root/pid")
    case "$pid" in
        ''|*[!0-9]*) ;;
        *)
            current=$(tr '\000' '\n' < "/proc/$pid/cmdline" 2>/dev/null | head -n 1)
            if [ "$current" = "$root/probe" ]; then kill -KILL "$pid" 2>/dev/null || true; fi
            ;;
    esac
fi
rm -f "$root/pid" "$root/probe" "$root/denis.onnx" "$root/libonnxruntime.so"
rmdir "$root"
REMOTE
    then
        printf 'Automatic cleanup unavailable. After reconnecting, remove only %s.\n' "$remote" >&2
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"${adb[@]}" push "$probe" "$remote/probe" >&2
"${adb[@]}" push "$runtime" "$remote/libonnxruntime.so" >&2
"${adb[@]}" push "$model" "$remote/denis.onnx" >&2
"${adb[@]}" shell -T sh -s "$remote" "$probe_sha" "$ort_sha" "$model_sha" <<'REMOTE'
set -eu
root=$1
cd "$root"
printf '%s  %s\n' "$2" probe "$3" libonnxruntime.so "$4" denis.onnx | sha256sum -c - >&2
chmod 700 probe
# Override shell argv without evaluating any model-derived content.
bounded() {
    timeout -k 5 180 sh -c 'root=$1; shift; echo $$ > "$root/pid"; exec "$root/probe" "$@"' c63 "$root" "$@"
    rm -f "$root/pid"
}
bounded --self-test
bounded "$root/libonnxruntime.so" "$root/denis.onnx" 2 arena
bounded --release-check "$root/libonnxruntime.so" "$root/denis.onnx"
REMOTE
