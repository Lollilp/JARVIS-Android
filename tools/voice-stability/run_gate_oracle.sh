#!/usr/bin/env bash
# Host Java preflight requires already compiled Android app classes and a real org.json JAR.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
: "${JARVIS_APP_CLASSPATH:?Set JARVIS_APP_CLASSPATH to app Java classes, Android platform android.jar, org.json and the model facade JARs}"
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
javac -encoding UTF-8 -cp "$JARVIS_APP_CLASSPATH" -d "$scratch" "$here/RussianGateOracle.java"
java -cp "$scratch:$JARVIS_APP_CLASSPATH" com.desmond.gptwake.RussianGateOracle
