#!/usr/bin/env bash
set -euo pipefail
json_jar=${1:?Pass the JSON JAR}
bc_jar=${2:?Pass the Bouncy Castle 1.81 JAR}
pin=70a6cab40052704f2b4d4163de2721a5199b5a88
src=cloud-core-lab/src/main/java/com/desmond/cloudcore
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
for source in IntentEngine CommandLibrary SignedLibraryUpdate LanguageLibraryStore; do
  git show "$pin:$src/$source.java" > "$work/$source.java"
done
for source in build_library.py library.json ru-morphology.json; do
  git show "$pin:cloud-core-lab/commands/$source" > "$work/$source"
done
python3 "$work/build_library.py" "$work/library.json" "$work/ru-morphology.json" "$work/builtin.json"
javac -cp "$json_jar:$bc_jar" -d "$work/classes" "$work"/*.java cloud-core-lab/commands/LegacyLibraryProbe.java
java -cp "$work/classes:$json_jar:$bc_jar" com.desmond.cloudcore.LegacyLibraryProbe "$work/builtin.json" \
  cloud-core-lab/commands/updates/library-v4.jarlib cloud-core-lab/commands/updates/library-v5.jarlib "$work/store"
