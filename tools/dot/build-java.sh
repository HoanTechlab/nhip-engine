#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
lib=server/services/cell/build/install/cell/lib
src=server/services/gateway/src/test/java/bzn/gateway
mkdir -p local
out=$(mktemp -d local/dot-java.XXXXXX)
trap 'rm -rf -- "$out"' EXIT
javac --release 25 -encoding UTF-8 -cp "$lib/*" -d "$out" tools/dot/DotMain.java \
    "$src"/support/{TestKeys,TestClient}.java "$src"/dev/{RoundFixture,ClockFixture}.java \
    server/examples/test-games/src/main/java/bzn/games/{CounterFixture,DuelFixture}.java
jar --create --file local/dot-demo.jar -C "$out" .
