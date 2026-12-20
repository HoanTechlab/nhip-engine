#!/usr/bin/env bash
# Chỉ dùng bên trong môi trường Python của Dot. Sinh giao thức ngoài cây mã.
set -euo pipefail
cd "$(dirname "$0")/../.."
generated=$(mktemp -d)
trap 'rm -rf -- "$generated"' EXIT
python3 -B -m grpc_tools.protoc -I protocol/proto --python_out="$generated" \
    protocol/proto/bzn/{common,client}/v1alpha1/*.proto
export PYTHONPATH="$generated"
if [[ ${1:-} == --test && $# == 1 ]]; then
    python3 -B -m unittest discover -s tools/dot/load
else
    python3 -B tools/dot/load/probe.py "$@"
fi
