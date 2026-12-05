#!/usr/bin/env bash
set -euo pipefail
apk=${1:?Usage: verify-apk-certificate.sh apk}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME}}
here="$(cd "$(dirname "$0")" && pwd)"
expected="$(cat "$here/signing-certificate.sha256")"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
signature="$("$sdk/build-tools/37.0.0/apksigner" verify --verbose --print-certs "$apk")"
actual="$(printf '%s\n' "$signature" | sed -nE 's/^.*certificate SHA-256 digest: ([0-9a-f]{64})$/\1/p')"
if [[ "$actual" != "$expected" ]]; then
  echo 'APK certificate does not match the pinned Cloud Core Lab certificate.' >&2
  exit 1
fi
printf '%s\n' "$signature"
