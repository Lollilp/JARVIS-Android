#!/usr/bin/env bash
# Check the upstream archive before selecting the four inference assets.
set -euo pipefail
archive="${1:?Path to the pinned model archive}"
asset_root="${2:?Path to the asset root}"
here="$(cd "$(dirname "$0")" && pwd)"
upstream=sherpa-onnx-small-zipformer-ru-2024-09-18
printf 'f766cea7df7e7204a5eac9edfba2d05e7546523a88e803f4a110b1865358d51a  %s\n' "$archive" | sha256sum --check
mkdir -p "$asset_root/ru-zipformer"
while read -r _ name; do
  tar -xOf "$archive" "$upstream/$name" > "$asset_root/ru-zipformer/$name"
done < "$here/SHA256SUMS.txt"
(cd "$asset_root/ru-zipformer" && sha256sum --check "$here/SHA256SUMS.txt")
