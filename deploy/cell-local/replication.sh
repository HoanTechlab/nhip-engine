#!/bin/bash
# Kiểm tra sao chép và giúp bản sao nối lại sau lỗi xám của bản chính cũ.
#   ./replication.sh status          đọc trạng thái ghi đồng bộ qua dịch vụ -rw
#   ./replication.sh retry-receiver  thử nối lại tiến trình nhận WAL đang kẹt, một lượt hữu hạn
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
CELL="$D/cell.sh"
NS=bzn
DB=${BZN_CELL_DB:-wallet-db}
AFTER=${BZN_WALRCV_GUARD_AFTER:-10}

die() { printf '[replication] %s\n' "$*" >&2; exit 1; }
k() { timeout -k 1 5 "$CELL" kubectl --request-timeout=4s -n "$NS" "$@"; }

read_primary() {
  local cluster target method durability quorum endpoints state
  cluster=$(k get cluster "$DB" -o jsonpath='{.status.currentPrimary}{" "}{.status.targetPrimary}{" "}{.spec.postgresql.synchronous.method}{" "}{.spec.postgresql.synchronous.number}{" "}{.spec.postgresql.synchronous.dataDurability}{" "}{.spec.postgresql.synchronous.failoverQuorum}') || die 'không đọc được trạng thái CloudNativePG'
  read -r PRIMARY target method REQUIRED durability quorum <<<"$cluster"
  [ -n "$PRIMARY" ] && [ "$PRIMARY" = "$target" ] || die 'CloudNativePG chưa xác nhận bản chính'
  [ "$method" = any ] && [[ "$REQUIRED" =~ ^[12]$ ]] && [ "$durability" = required ] && [ "$quorum" = true ] ||
    die 'cần cấu hình Q1 hoặc Q2 có kiểm tra điều kiện nâng'
  endpoints=$(k get endpointslices -l "kubernetes.io/service-name=$DB-rw" -o jsonpath='{range .items[*].endpoints[?(@.conditions.ready==true)]}{.targetRef.name}{"\n"}{end}') || die 'không đọc được đích ghi'
  [ "$endpoints" = "$PRIMARY" ] || die 'dịch vụ ghi chưa trỏ duy nhất tới bản chính'
  state=$(k exec "$PRIMARY" -c postgres -- psql -U postgres -d postgres -XAt -v ON_ERROR_STOP=1 -c "
    SELECT NOT pg_is_in_recovery() AND current_setting('fsync') = 'on'
      AND current_setting('synchronous_commit') = 'on'
      AND current_setting('synchronous_standby_names') LIKE 'ANY $REQUIRED (%',
      count(*) FILTER (WHERE state = 'streaming' AND sync_state = 'quorum' AND flush_lsn IS NOT NULL)
    FROM pg_stat_replication") || die 'bản chính không trả lời truy vấn kiểm tra'
  [[ "$state" =~ ^t\|[0-9]+$ ]] || die 'PostgreSQL chưa ghi theo cấu hình đồng bộ yêu cầu'
  STREAMING=${state#*|}
}

retry_replica() {
  local result
  result=$(k exec -i "$1" -c postgres -- sh -s -- "$AFTER" "$DB-rw.$NS.svc.cluster.local" <<'POD'
set -eu
pg_isready -q -t 2 -h "$2" || exit 0
pid=$(psql -U postgres -d postgres -XAt -v ON_ERROR_STOP=1 -v age="$1" <<'SQL'
SELECT pid FROM pg_stat_activity
WHERE pg_is_in_recovery() AND backend_type = 'walreceiver'
  AND wait_event = 'LibpqwalreceiverConnect'
  AND backend_start <= now() - make_interval(secs => :'age'::int)
  AND NOT EXISTS (SELECT 1 FROM pg_stat_wal_receiver);
SQL
)
case "$pid" in ''|*[!0-9]*) exit 0 ;; esac
# Xác nhận PID vẫn chỉ tới tiến trình nhận WAL đang mở kết nối.
title=$(tr '\000' ' ' 2>/dev/null < "/proc/$pid/cmdline") || exit 0
title=$(printf '%s\n' "$title" | sed 's/ *$//')
case "$title" in
  'postgres: walreceiver'|'postgres: '*': walreceiver')
    pg_ctl kill TERM "$pid" >/dev/null
    printf '%s\n' "$pid"
    ;;
esac
POD
) || return 1
  [ -z "$result" ] || printf 'Đã yêu cầu %s nối lại tiến trình nhận WAL (pid %s)\n' "$1" "$result"
}

case "${1:-}" in
  status)
    read_primary
    printf 'Bản chính %s có %s bản sao đồng bộ đang truyền WAL, cần %s để xác nhận ghi\n' "$PRIMARY" "$STREAMING" "$REQUIRED"
    [ "$STREAMING" -ge "$REQUIRED" ]
    ;;
  retry-receiver)
    [[ "$AFTER" =~ ^[1-9][0-9]{0,8}$ ]] || die 'BZN_WALRCV_GUARD_AFTER cần số giây nguyên dương'
    read_primary
    [ "$STREAMING" -lt "$REQUIRED" ] || exit 0
    replicas=$(k get pods -l "cnpg.io/cluster=$DB,cnpg.io/instanceRole=replica" -o jsonpath='{.items[*].metadata.name}')
    checked=0
    for replica in $replicas; do
      [ "$replica" != "$PRIMARY" ] || continue
      retry_replica "$replica" || continue
      checked=$((checked + 1))
    done
    [ "$checked" -gt 0 ] || die 'không đọc được bản sao nào'
    ;;
  *) sed -n '2,4p' "$0" >&2; exit 2 ;;
esac
