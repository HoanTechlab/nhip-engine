#!/usr/bin/env bash
# Đo ngắn trên từng PostgreSQL tạm. Không đọc cấu hình kết nối của cụm.
set -euo pipefail
cd "$(dirname "$0")/../../.."
umask 077
image='postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328'
seconds=${BZN_LOCAL_SECONDS:-30}
lanes=${BZN_LOCAL_LANES:-8}
limit=${BZN_LOCAL_INFLIGHT:-384}
players=${BZN_LOCAL_PLAYERS:-5000}
if (( $# == 0 )); then set -- 2000; fi
for value in "$seconds" "$lanes" "$limit" "$players" "$@"; do
  [[ "$value" =~ ^[1-9][0-9]{0,7}$ ]] || { echo 'Cần số nguyên dương' >&2; exit 2; }
done
for rate in "$@"; do
  (( seconds <= 7200 && seconds * rate <= 100000000 && seconds * rate % 50 == 0 )) ||
    { echo 'Cần lịch theo bội số 50 lượt, tối đa 100 triệu lượt và 7200 giây' >&2; exit 2; }
done
mkdir -p local
out=$(mktemp -d local/wallet-local-XXXXXXXX)
echo "Kết quả ở $out"
ss -ltnpH >"$out/before.ports"
./gradlew -q :server:services:wallet:drillDist
lib='server/services/wallet/build/drill/lib/*'
unset BZN_JDBC_DATABASE BZN_JDBC_URL

measure_wallet_rate() (
  local rate=$1 prefix=$2 id addr port ready=0
  ss -ltnpH >"$prefix.ports"
  df -B1 . | tail -1 | awk '{print "Dung lượng trống tại thư mục kết quả", $4, "byte"}'
  POSTGRES_PASSWORD=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
  export POSTGRES_PASSWORD
  id=$(docker run --rm -d -e POSTGRES_PASSWORD -p 127.0.0.1::5432 "$image" -c fsync=on -c synchronous_commit=on)
  trap 'docker stop --time 8 "$id" >/dev/null' EXIT
  trap 'exit 130' INT TERM
  addr=$(docker port "$id" 5432/tcp)
  [[ "$addr" =~ ^127\.0\.0\.1:[0-9]+$ ]]
  port=${addr##*:}
  docker ps --filter "id=$id" --format '{{.Image}} {{.Ports}} {{.Status}}'
  for attempt in {1..100}; do
    if docker exec "$id" pg_isready -h 127.0.0.1 -U postgres >/dev/null 2>&1; then ready=1; break; fi
    sleep 0.25
  done
  (( ready )) || { echo 'Kho thử chưa sẵn sàng' >&2; exit 1; }
  ss -ltnpH "sport = :$port" >"$prefix.bound"
  docker port "$id" 5432/tcp | grep -Fx "$addr" >/dev/null
  [[ $(docker exec "$id" psql -XAtq -U postgres -c "SELECT current_setting('fsync')='on'
         AND current_setting('synchronous_commit')='on' AND NOT pg_is_in_recovery()") == t ]]
  export BZN_JDBC_URL="jdbc:postgresql://$addr/postgres?user=postgres&password=$POSTGRES_PASSWORD"
  unset POSTGRES_PASSWORD
  java -Xmx512m -cp "$lib" bzn.wallet.pg.CellDrill setup --players "$players" >"$prefix.setup" 2>&1
  java -Xmx512m -cp "$lib" bzn.wallet.pg.CellDrill run --mix balanced --seconds "$seconds" --rate "$rate" \
      --max-inflight "$limit" --lanes "$lanes" >"$prefix.log" 2>&1
  unset BZN_JDBC_URL
  sed -n 's/^DRILL_RESULT //p' "$prefix.log" >"$prefix.json"
  python3 -B deploy/cell-local/grade_wallet.py local "$limit" "$rate" 0 "$seconds" short \
      <"$prefix.json" >"$prefix.grade"
  docker exec "$id" psql -XAtq -U postgres -c 'SELECT pg_database_size(current_database()),wal_bytes FROM pg_stat_wal' >"$prefix.size"
  python3 - "$prefix.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding='utf-8') as source:
    r = json.load(source)
f = r["fixedRate"]
print(f'Lịch {f["rate"]}/s trong {r["seconds"]} giây | đến lịch {f["offered"]} | đã gửi {f["started"]} | '
      f'chưa gửi vì đầy {f["capacityDrops"]} | lỡ lịch {f["scheduleMisses"]}')
print(f'Xong trong lịch {f["businessInWindow"]} ({f["businessPerSec"]:.2f}/s) | '
      f'xong sau lịch {f["businessCompleted"] - f["businessInWindow"]} | có biên nhận {r["ackedTx"]} | '
      f'từ chối nghiệp vụ {r["rejected"]} | lần ví báo quá tải {f["overloaded"]}')
print(f'Lệnh ví thành công {r["okOps"]} | p99 giao dịch {f["businessLatencyMs"]["p99"]} ms | '
      f'p99 lệnh {r["latencyMs"]["p99"]} ms')
PY
)
i=0
for rate in "$@"; do
  i=$((i + 1))
  measure_wallet_rate "$rate" "$out/$i-$rate"
done
