#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../client/packages/web-check"
pnpm --dir ../protocol generate
node --input-type=module <<'JS'
import { runnerImport } from "vite";
const { module: build } = await runnerImport("./browser/global-setup.ts");
await build.default();
JS
