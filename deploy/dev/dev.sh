#!/bin/bash
# Dựng/dừng môi trường dev. usage: ./dev.sh up [--loopback] | down [--volumes] | status | psql
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$D/../.." && pwd)
SECRET="$ROOT/.secrets/dev/pg_password"
FILES=(-f "$D/compose.yaml")

init_secret() {
  [ -s "$SECRET" ] && return
  mkdir -p "$(dirname "$SECRET")"; chmod 700 "$ROOT/.secrets" "$(dirname "$SECRET")"
  head -c 24 /dev/urandom | base64 | tr -dc A-Za-z0-9 | head -c 24 > "$SECRET"
  # Container đọc file qua bind mount bằng user postgres: file phải đọc được (0444), thư mục cha giữ 0700.
  chmod 444 "$SECRET"
}

check_ports_free() {
  local busy=0 p
  for p in "${BZN_PG_PORT:-15432}" "${BZN_NATS_PORT:-14222}" "${BZN_VALKEY_PORT:-16379}"; do
    if ss -ltnH "sport = :$p" | grep -q .; then echo "port $p đang có dịch vụ khác dùng; đặt BZN_*_PORT khác" >&2; busy=1; fi
  done
  [ $busy = 0 ]
}

case "${1:-}" in
  up)
    init_secret
    if [ "${2:-}" = --loopback ]; then check_ports_free; FILES+=(-f "$D/compose.loopback.yaml"); fi
    docker compose "${FILES[@]}" up -d --wait
    docker compose "${FILES[@]}" ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}'
    ;;
  down)
    if [ "${2:-}" = --volumes ]; then docker compose "${FILES[@]}" down -v; else docker compose "${FILES[@]}" down; fi
    ;;
  status) docker compose "${FILES[@]}" ps ;;
  psql) docker compose "${FILES[@]}" exec postgres psql -U bzn -d bzn ;;
  *) echo "usage: $0 up [--loopback] | down [--volumes] | status | psql" >&2; exit 2 ;;
esac
