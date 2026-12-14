#!/usr/bin/env bash
set -euo pipefail
api=${1:?Cần gói bzn-archetypes}
out=${2:?Cần thư mục kết quả}
src=$(dirname "$0")
mkdir -p "$out"
stage=$(mktemp -d "$out/module.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
mkdir -p "$stage/classes/META-INF/services" "$stage/probe"
javac --release 25 -encoding UTF-8 -cp "$api" -d "$stage/classes" "$src/SignalModule.java"
printf '%s\n' sample.SignalModule >"$stage/classes/META-INF/services/bzn.cluster.room.GameModule"
jar --create --date=2026-01-01T00:00:00Z --file "$stage/signals.jar" -C "$stage/classes" .
javac --release 25 -encoding UTF-8 -cp "$api" -d "$stage/probe" "$src/Probe.java"
java -cp "$api:$stage/signals.jar:$stage/probe" Probe
mv "$stage/signals.jar" "$out/signals.jar"
