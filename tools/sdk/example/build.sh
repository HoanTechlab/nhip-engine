#!/usr/bin/env bash
set -euo pipefail
api=${1:?Cần gói bzn-archetypes}
out=${2:?Cần thư mục kết quả}
src=$(dirname "$0")
mkdir -p "$out"
stage=$(mktemp -d "$out/module.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
build_module() {
    local name=$1 provider=$2
    local classes="$stage/$name"
    mkdir -p "$classes/META-INF/services"
    javac --release 25 -encoding UTF-8 -cp "$api" -d "$classes" "$src/$provider.java"
    printf 'sample.%s\n' "$provider" >"$classes/META-INF/services/bzn.cluster.room.GameModule"
    jar --create --date=2026-01-01T00:00:00Z --file "$stage/$name.jar" -C "$classes" .
}
build_module signals SignalModule
build_module high-choice HighChoiceModule
build_module word-chain WordChainModule
mkdir -p "$stage/probe"
javac --release 25 -encoding UTF-8 -cp "$api" -d "$stage/probe" "$src/Probe.java"
java -cp "$api:$stage/signals.jar:$stage/high-choice.jar:$stage/word-chain.jar:$stage/probe" Probe
mv "$stage/signals.jar" "$stage/high-choice.jar" "$stage/word-chain.jar" "$out/"
