#!/usr/bin/env bash
# Pin the independent, offline test-only formant synthesizer for Linux x86_64.
set -euo pipefail
test "$(uname -m)" = x86_64
mkdir -p "${1:?Usage: fetch-espeak.sh <output-directory>}"
output="$(cd "$1" && pwd)"
download="$(mktemp -d)"
trap 'rm -rf "$download"' EXIT
while read -r sha path; do
  archive="$download/${path##*/}"
  curl --fail --silent --show-error --location --retry 3 --max-time 60 \
    "https://deb.debian.org/debian/pool/main/$path" -o "$archive"
  printf '%s  %s\n' "$sha" "$archive" | sha256sum --check --status
  dpkg-deb -x "$archive" "$output"
done <<'PACKAGES'
a11396a690f85f55e6e6b2965505237ddf3dc95c51936aa61de936f1ccf8f4d0 e/espeak-ng/espeak-ng_1.51+dfsg-10+deb12u2_amd64.deb
573f5661c6a5adcf949018baad158c4c773bf5579390ee5235a890f1cd694106 e/espeak-ng/espeak-ng-data_1.51+dfsg-10+deb12u2_amd64.deb
2b127a95b50d92cbd7a615968d2ac1566e1cbc87e27bcda0c2894afb2407c6d2 e/espeak-ng/libespeak-ng1_1.51+dfsg-10+deb12u2_amd64.deb
5309759e4d129c7d9a601240cc6e62820ecfa86a1a98e207992ffa6a572dbcd2 p/pcaudiolib/libpcaudio0_1.2-2_amd64.deb
9d60de6918ace0b10e3e4e95421befd08aaf03b5b2a3d71ceb799e0cf259916f s/sonic/libsonic0_0.2.0-12_amd64.deb
PACKAGES
mkdir -p "$output/bin"
cat > "$output/bin/espeak-ng" <<'WRAPPER'
#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
export ESPEAK_DATA_PATH="$root/usr/lib/x86_64-linux-gnu"
export LD_LIBRARY_PATH="$ESPEAK_DATA_PATH${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
exec "$root/usr/bin/espeak-ng" "$@"
WRAPPER
chmod 755 "$output/bin/espeak-ng"
"$output/bin/espeak-ng" --version
