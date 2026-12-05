#!/usr/bin/env bash
# Run the synthetic benchmark against an installed, matching APK pair.
set -euo pipefail
split=${1:-holdout}
profile=${2:-450}
case "$split" in tuning|holdout|p2-control) ;; *) exit 2 ;; esac
case "$profile" in 450|550|650) ;; *) exit 2 ;; esac
adb_cmd=${ADB:-adb}
report="$(mktemp)"
trap 'rm -f "$report"' EXIT
"$adb_cmd" shell am instrument -w \
  -e class com.desmond.gptwake.NativeRussianStabilityTest \
  -e voiceSplit "$split" -e voiceProfile "$profile" \
  com.desmond.gptwake.jarvis24tdlibbeta505.test/androidx.test.runner.AndroidJUnitRunner | tee "$report"
python3 - "$report" "$split" "$profile" <<'PY'
import json
from pathlib import Path
import sys

raw = Path(sys.argv[1]).read_text(encoding="utf-8")
prefix = "VOICE_BENCHMARK "
lines = [line for line in raw.splitlines() if line.startswith(prefix)]
if len(lines) != 1 or "OK (1 test)" not in raw:
    sys.exit("Benchmark failed or produced no metrics. Check the device and APK pair.")
result = json.loads(lines[0][len(prefix):])
if result["split"] != sys.argv[2] or result["profile_ms"] != int(sys.argv[3]):
    sys.exit("Benchmark reported a different split or VAD profile.")
PY
