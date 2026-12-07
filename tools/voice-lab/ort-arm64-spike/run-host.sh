#!/usr/bin/env bash
set -euo pipefail
exe=${1:?usage: run-host.sh PROBE ORT_SO MODEL REPEATS arena|no-arena (or release-check)}
ort="$(realpath "${2:?}")"
model=${3:?}
test "$(sha256sum "$ort" | cut -d ' ' -f 1)" = b5c9d4f124d24707f514dad926dc181820807178855df1c528e3addb2dd0e6f7
test "$(sha256sum "$model" | cut -d ' ' -f 1)" = 879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841
if [[ ${4:-} == release-check ]]; then
    exec timeout -k 2s 180s "$exe" --release-check "$ort" "$model"
fi
exec timeout -k 2s 180s "$exe" "$ort" "$model" "${4:?}" "${5:?}"
