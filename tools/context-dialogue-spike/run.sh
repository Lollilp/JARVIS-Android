#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo 'Usage: bash tools/context-dialogue-spike/run.sh EXISTING_BCPROV_1.81_JAR EXISTING_API32_ANDROID_ALL_JAR' >&2
  exit 2
fi

repo="$(cd "$(dirname "$0")/../.." && pwd)"
lab="$repo/tools/context-dialogue-spike"
assets="$repo/hybrid-core/src/main/assets"
bc="$(realpath "$1")"
android="$(realpath "$2")"
if [[ ! -r "$bc" || ! -r "$android" ]]; then
  echo 'Both existing dependency JARs must be readable.' >&2
  exit 2
fi

java=java
javac=javac
if [[ -n "${JAVA_HOME:-}" ]]; then
  java="$JAVA_HOME/bin/java"
  javac="$JAVA_HOME/bin/javac"
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir "$work/classes"
classpath="$bc:$android"
"$javac" --release 17 -encoding UTF-8 -cp "$classpath" -d "$work/classes" \
  "$repo"/hybrid-core/src/main/java/com/desmond/hybridcore/*.java "$lab"/*.java
"$java" -cp "$work/classes:$classpath" com.desmond.hybridcore.ContextSpikeTest "$assets"
