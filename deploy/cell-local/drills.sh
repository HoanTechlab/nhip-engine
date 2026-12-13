#!/bin/bash
# Diễn tập S5 trên ô thử (cell.sh up + cell.sh drill-image + cell.sh drill drill-setup setup trước).
#
#   ./drills.sh t-s5-1           làm chậm một bản sao, ghi, bản chính mất: mọi giao dịch đã báo thành công có trên máy được nâng
#   ./drills.sh t-s5-2           bản chính và bản sao nhanh cùng mất: hệ thống phải từ chối nâng bản sao chậm, ví dừng ghi;
#                                bản sao nhanh trở lại thì nâng nó, không mất giao dịch nào
#   ./drills.sh t-s5-2-control   đối chứng có mất dữ liệu; yêu cầu BZN_CELL_DB trỏ tới một cụm thử PostgreSQL riêng
#   ./drills.sh t-s5-3           mất một zone dưới tải: bản sao Q1, bản chính Q1, bản sao Q2, NATS R3
#   ./drills.sh t-s5-3a | t-s5-3b | t-s5-3c | nats   chạy riêng một bước của T-S5-3
#   ./drills.sh t-s5-5           thông lượng và p99 của Wallet Service theo chế độ đồng bộ (async, Q1, Q2) và số client
#                                (BZN_T55_MODES, BZN_T55_CLIENTS, BZN_T55_SECONDS, BZN_T55_RATE)
#                                BZN_T55_REQUIRE_SLO=1 chấm nghiệm thu với Q1 và tải theo lịch từ 10000 lượt/giây.
#   ./drills.sh lag              độ trễ sao chép hiện tại (pg_stat_replication)
#   ./drills.sh heal             gỡ mọi lỗi đã cài (nối lại mạng, bỏ đóng băng node, bỏ tc), chờ ô lành
#
# Kiểu "mất zone" (BZN_FAULT):
#   isolate (mặc định)  cắt mạng node của zone: bỏ mọi gói vào/ra eth0 của node (iptables trong netns của node). Kết nối
#                       mới không được trả lời, kết nối cũ im lặng; tiến trình trong zone vẫn chạy (giống zone bị cắt mạng).
#   freeze              đóng băng node (`docker pause`): tiến trình dừng nhưng nhân Linux vẫn bắt tay TCP và ACK dữ liệu
#                       (lỗi "xám", giống máy treo hoặc tiến trình kẹt I/O). Trả lại bằng `docker unpause` (IP không đổi).
# BZN_WALRCV_GUARD=1 chạy replication.sh retry-receiver định kỳ trong diễn tập để giải kẹt sau khi đã nâng bản chính.
# Bản sao "chậm" = giới hạn băng thông và thêm độ trễ trên đường từ node của bản chính tới pod của bản sao đó (tc netem
# lọc theo IP đích), nên bản sao thực sự thiếu WAL.
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
CELL="$D/cell.sh"
REPLICATION="$D/replication.sh"
NS=bzn
CLUSTER=${BZN_CELL_CLUSTER:-bzn-cell}
[[ "$CLUSTER" =~ ^[a-z][a-z0-9-]{0,23}[a-z0-9]$ ]] || { echo "BZN_CELL_CLUSTER: cần tên dài 2–25 ký tự" >&2; exit 2; }
DB=${BZN_CELL_DB:-wallet-db}
[[ "$DB" =~ ^[a-z][a-z0-9-]{0,23}[a-z0-9]$ ]] || { echo "BZN_CELL_DB: cần tên Kubernetes dài 2–25 ký tự" >&2; exit 2; }
SLOW_RATE=${BZN_SLOW_RATE:-2mbit}
SLOW_DELAY=${BZN_SLOW_DELAY:-200ms}
RUN_CLIENTS=${BZN_DRILL_CLIENTS:-32}
FAULT=${BZN_FAULT:-isolate}
GUARD=${BZN_WALRCV_GUARD:-0}
case "$FAULT" in isolate|freeze) ;; *) echo "BZN_FAULT phải là isolate hoặc freeze" >&2; exit 2 ;; esac

k() { "$CELL" kubectl "$@"; }
log() { echo "[drill $(date -u +%H:%M:%S)] $*" >&2; }
die() { echo "[drill] LỖI: $*" >&2; exit 1; }
now_ms() { date +%s%3N; }

primary() { k -n "$NS" get cluster "$DB" -o jsonpath='{.status.currentPrimary}'; }
node_of() { k -n "$NS" get pod "$1" -o jsonpath='{.spec.nodeName}'; }
ip_of() { k -n "$NS" get pod "$1" -o jsonpath='{.status.podIP}'; }
replicas() { k -n "$NS" get pods -l "cnpg.io/cluster=$DB,cnpg.io/instanceRole=replica" -o jsonpath='{.items[*].metadata.name}'; }

kind_nodes() { docker ps -a --filter "label=io.x-k8s.kind.cluster=$CLUSTER" --format '{{.Names}}'; }

require_kind_node() {
  [ "$(docker inspect -f '{{index .Config.Labels "io.x-k8s.kind.cluster"}}' "$1" 2>/dev/null)" = "$CLUSTER" ] ||
    die "node $1 không thuộc cụm $CLUSTER"
}

ISOLATE_RULES=("INPUT -i eth0 -j DROP" "OUTPUT -o eth0 -j DROP" "FORWARD -i eth0 -j DROP" "FORWARD -o eth0 -j DROP")

isolate() {
  local r
  for r in "${ISOLATE_RULES[@]}"; do
    # shellcheck disable=SC2086
    docker exec "$1" iptables -I ${r/ / 1 }
  done
}

unisolate() {
  local r
  for r in "${ISOLATE_RULES[@]}"; do
    # shellcheck disable=SC2086
    while docker exec "$1" iptables -D $r 2>/dev/null; do :; done
  done
}

zone_down() { # node
  require_kind_node "$1"
  log "mất zone: $1 ($FAULT)"
  case "$FAULT" in
    isolate) isolate "$1" ;;
    freeze) docker pause "$1" >/dev/null ;;
  esac
}

zone_up() { # node
  require_kind_node "$1"
  case "$FAULT" in
    isolate) unisolate "$1" ;;
    freeze) docker unpause "$1" >/dev/null 2>&1 || true ;;
  esac
  log "trả lại zone: $1"
}

guard_loop() {
  while [ -f "$1/running" ]; do
    "$REPLICATION" retry-receiver 2>/dev/null | tee -a "$1/retries" >&2 || true
    sleep 2
  done
}

GUARD_DIR=""
GUARD_PID=""
guard_start() {
  [ "$GUARD" = 1 ] || return 0
  GUARD_DIR=$(mktemp -d)
  : >"$GUARD_DIR/running"
  : >"$GUARD_DIR/retries"
  guard_loop "$GUARD_DIR" &
  GUARD_PID=$!
  log 'bật bộ canh tiến trình nhận WAL'
}

guard_stop() { # in số lần can thiệp
  [ -n "$GUARD_DIR" ] || return 0
  local n
  rm -f "$GUARD_DIR/running"
  wait "$GUARD_PID" || true
  n=$(wc -l <"$GUARD_DIR/retries")
  rm "$GUARD_DIR/retries"
  rmdir "$GUARD_DIR"
  GUARD_DIR=""
  echo "  bộ canh walreceiver: $n lần gửi SIGTERM"
}

slow() { # node nguồn, IP đích
  require_kind_node "$1"
  log "làm chậm đường $1 → $2 ($SLOW_DELAY, $SLOW_RATE)"
  docker exec "$1" tc qdisc add dev eth0 root handle 1: prio
  docker exec "$1" tc qdisc add dev eth0 parent 1:3 handle 30: netem delay "$SLOW_DELAY" rate "$SLOW_RATE"
  docker exec "$1" tc filter add dev eth0 parent 1:0 protocol ip prio 3 u32 match ip dst "$2/32" flowid 1:3
}

unslow_all() {
  local n
  for n in $(kind_nodes); do
    docker exec "$n" tc qdisc del dev eth0 root 2>/dev/null || true
  done
}


cmd_lag() {
  # Chụp riêng thời gian chờ bản sao và đĩa. CellDrill lấy mẫu bằng BZN_DRILL_JAVA_OPTS=-Dbzn.measureEvery=1.
  "$CELL" psql "SELECT wait_event_type, wait_event, count(*) FROM pg_stat_activity
    WHERE wait_event = 'SyncRep' OR wait_event_type = 'IO' GROUP BY 1, 2 ORDER BY 1, 2"
  "$CELL" psql "SELECT sum(fsyncs), sum(fsync_time) FROM pg_stat_io WHERE object = 'wal'"
  "$CELL" psql "SELECT application_name, state, sync_state, pg_wal_lsn_diff(sent_lsn, flush_lsn) AS unflushed_bytes,
    pg_wal_lsn_diff(pg_current_wal_lsn(), flush_lsn) AS behind_bytes,
    coalesce(extract(epoch FROM flush_lag) * 1000, 0)::int AS flush_lag_ms,
    coalesce(extract(epoch FROM replay_lag) * 1000, 0)::int AS replay_lag_ms FROM pg_stat_replication ORDER BY 1"
}

wait_healthy() {
  local i state streaming
  for i in $(seq 1 180); do
    state=$(k --request-timeout=5s -n "$NS" get cluster "$DB" \
      -o jsonpath='{.status.readyInstances}/{.status.phase}' 2>/dev/null) || state=""
    if [ "$state" = '3/Cluster in healthy state' ]; then
      # Ready không chứng minh sao chép hoạt động (ví dụ bản sao lệch dòng WAL sau lượt đối chứng).
      streaming=$(timeout -k 1 5 "$CELL" psql "SELECT count(*) FROM pg_stat_replication WHERE state = 'streaming' AND flush_lsn IS NOT NULL" 2>/dev/null) || streaming=""
      [ "$streaming" != 2 ] || return 0
    fi
    sleep 5
  done
  die "ô chưa có 3 pod sẵn sàng và 2 bản sao đang sao chép; kiểm tra 'drills.sh lag' và log PostgreSQL"
}

cmd_heal() {
  local n
  for n in $(kind_nodes); do
    docker unpause "$n" >/dev/null 2>&1 || true
    unisolate "$n"
  done
  unslow_all
  log "chờ 3 bản sẵn sàng"
  wait_healthy
  k -n "$NS" rollout status statefulset/nats --timeout=600s >/dev/null
  log "ô lành: bản chính $(primary)"
}

set_quorum() { # true|false
  k -n "$NS" patch cluster "$DB" --type merge \
    -p "{\"spec\":{\"postgresql\":{\"synchronous\":{\"failoverQuorum\":$1}}}}" >/dev/null
}

# Chờ bản chính đổi khỏi $1 trong tối đa $2 giây; in tên bản chính mới, hoặc rỗng nếu không đổi.
wait_promotion() {
  local old=$1 limit=$2 t0 p
  t0=$SECONDS
  while [ $((SECONDS - t0)) -lt "$limit" ]; do
    p=$(primary)
    if [ -n "$p" ] && [ "$p" != "$old" ] &&
       k -n "$NS" get pod "$p" -o jsonpath='{.metadata.labels.cnpg\.io/instanceRole}' | grep -q primary; then
      echo "$p"
      return
    fi
    sleep 1
  done
  echo ""
}

result_of() { "$CELL" drill-wait "$1" | grep '^DRILL_RESULT' | sed 's/^DRILL_RESULT //'; }

check_no_loss() { # json, [recovered]
  python3 - "$1" "${2:-}" <<'PY'
import json, sys
r = json.loads(sys.argv[1])
keys = ("missingAckedTx", "ackStateMismatches", "balanceMismatches", "invariantViolations")
if sys.argv[2] == "recovered":
    keys += ("errors", "rejected", "unresolvedAccounts")
bad = {k: r[k] for k in keys if r[k] != 0}
if r["ackedTx"] <= 0:
    sys.exit("Lượt diễn tập chưa có giao dịch đã xác nhận để đối soát")
print(f"  đã báo thành công: {r['ackedTx']} giao dịch; thiếu trên DB chính: {r['missingAckedTx']}; "
      f"sai trạng thái: {r.get('ackStateMismatches', 0)}; "
      f"số dư lệch: {r['balanceMismatches']}; vi phạm bất biến: {r['invariantViolations']}; "
      f"tài khoản có lệnh chưa rõ: {r['unresolvedAccounts']}")
print(f"  {r['okPerSec']} thao tác/giây; p50 {r['latencyMs']['p50']} ms, p99 {r['latencyMs']['p99']} ms; "
      f"lâu nhất không ghi được: {r['maxStallMs']} ms (từ giây {r['stallStartMs'] / 1000:.1f})")
sys.exit(1 if bad else 0)
PY
}

# Dùng cửa sổ một giây nằm trọn trong sự cố để kiểm tiến độ, tránh đếm xác nhận nằm ngoài hai biên.
check_fault_writes() { # job, lúc bắt đầu, lúc kết thúc (ms), writing|paused
  k -n "$NS" logs --timestamps "job/$1" | python3 -c '
from datetime import datetime
import re, sys

start, end = map(int, sys.argv[1:3])
mode = sys.argv[3]
ticks = []
for line in sys.stdin:
    match = re.match(r"(\S+) DRILL_TICK t=(\d+) ok/s=(\d+) ", line)
    if match:
        stamp = datetime.fromisoformat(match[1].replace("Z", "+00:00"))
        if int(match[2]) != len(ticks) + 1:
            sys.exit("Nhật ký tải thiếu mẫu hoặc sai thứ tự")
        ticks.append((int(stamp.timestamp() * 1000), int(match[3])))

inside = [acks for (previous, _), (stamp, acks) in zip(ticks, ticks[1:])
          if start <= previous < stamp <= end]
if not inside or (mode == "paused" and not (ticks[0][0] <= start < end <= ticks[-1][0])):
    sys.exit("Thiếu nhật ký tải bao phủ cửa sổ cần kiểm tra")
total = sum(inside)
print(f"  {len(inside)} mẫu trong cửa sổ, {total} lệnh ví được xác nhận")
if (total > 0) != (mode == "writing"):
    sys.exit("Tiến độ ghi ví trong cửa sổ sự cố sai kỳ vọng")
' "$2" "$3" "$4"
}

start_run() { # tên, giây
  local i logs status
  DRILL_DETACH=1 "$CELL" drill "$1" run --seconds "$2" --clients "$RUN_CLIENTS" --lanes 8 --verify-timeout-s 900
  # Pod Ready chỉ nói tiến trình đã chạy. Chờ ví xác nhận đã ghi được trước khi cài lỗi.
  for i in $(seq 1 60); do
    status=$(k --request-timeout=5s -n "$NS" get job "$1" -o jsonpath='{.status.failed}/{.status.succeeded}')
    logs=$(k --request-timeout=5s -n "$NS" logs "job/$1" 2>/dev/null) || logs=""
    if [[ "$status" = 1/* || "$status" = */1 ]]; then
      printf '%s\n' "$logs" | tail -30 >&2
      die "job $1 kết thúc trước khi diễn tập"
    fi
    if grep -qE '^DRILL_TICK .* ok/s=[1-9][0-9]* ' <<<"$logs"; then return 0; fi
    sleep 2
  done
  die "job $1 chưa ghi được giao dịch nào trước khi cài lỗi"
}

t_s5_1() (
  "$CELL" mode q1 >/dev/null
  set_quorum true
  cmd_heal
  local p fast slow pnode t0 newp pdown=""
  trap 'if [ -n "$pdown" ]; then zone_up "$pdown"; fi; unslow_all; guard_stop' EXIT
  p=$(primary)
  read -r fast slow <<<"$(replicas)"
  pnode=$(node_of "$p")
  log "bản chính $p ($pnode); bản sao nhanh $fast, bản sao chậm $slow"
  slow "$pnode" "$(ip_of "$slow")"
  local name=t-s5-1-$FAULT r
  start_run "$name" 150
  guard_start
  sleep 45
  log "độ trễ sao chép trước sự cố:"
  cmd_lag >&2
  t0=$(now_ms)
  pdown=$pnode
  zone_down "$pnode"
  newp=$(wait_promotion "$p" 300)
  [ -n "$newp" ] || die "không nâng bản nào trong 300 giây"
  log "nâng $newp sau $(( $(now_ms) - t0 )) ms (mong đợi: bản sao nhanh $fast)"
  r=$(result_of "$name")
  zone_up "$pnode"
  pdown=""
  echo "T-S5-1 ($FAULT): bản chính $p mất; nâng $newp (bản sao chậm: $slow)"
  guard_stop
  check_no_loss "$r" && echo "T-S5-1 ($FAULT): ĐẠT" || { echo "T-S5-1 ($FAULT): KHÔNG ĐẠT"; return 1; }
  [ "$newp" = "$fast" ] || echo "  lưu ý: bản được nâng không phải bản sao nhanh"
)

t_s5_2() ( # quorum: true (nghiệm thu) | false (đối chứng)
  local quorum=$1 name p fast slow pnode fnode t0 newp r pause_start pause_end end lag early="" pdown="" fdown=""
  local duration=240
  trap 'if [ -n "$pdown" ]; then zone_up "$pdown"; fi; if [ -n "$fdown" ]; then zone_up "$fdown"; fi; unslow_all; guard_stop; set_quorum true' EXIT
  name=t-s5-2-$([ "$quorum" = true ] && echo quorum || echo control)-$FAULT
  "$CELL" mode q1 >/dev/null
  set_quorum "$quorum"
  cmd_heal
  if [ "$quorum" = true ]; then
    assert_sync_storage 1
    # Chừa thời gian quan sát sau 150 giây cô lập và thời gian nâng bản sao khi mạng trở lại.
    duration=330
  fi
  p=$(primary)
  read -r fast slow <<<"$(replicas)"
  pnode=$(node_of "$p")
  fnode=$(node_of "$fast")
  log "failoverQuorum=$quorum; bản chính $p ($pnode); bản sao nhanh $fast ($fnode); bản sao chậm $slow"
  slow "$pnode" "$(ip_of "$slow")"
  start_run "$name" "$duration"
  guard_start
  sleep 45
  lag=$(cmd_lag)
  printf '%s\n' "$lag" >&2
  awk -F'|' -v fast="$fast" -v slow="$slow" '
    $1 == fast && $2 == "streaming" && $3 == "quorum" { a = $5 }
    $1 == slow && $2 == "streaming" && $3 == "quorum" { b = $5 }
    END { exit !(a != "" && b != "" && b + 0 > a + 0) }
  ' <<<"$lag" || die 'chưa chứng minh bản sao chậm đang thiếu WAL'
  pdown=$pnode
  zone_down "$pnode"
  fdown=$fnode
  zone_down "$fnode"
  pause_start=$(now_ms)
  early=$(wait_promotion "$p" 150)
  newp=$early
  if [ -n "$early" ]; then
    log "đã nâng $early sau $(( $(now_ms) - pause_start )) ms khi chỉ còn bản sao chậm"
  else
    log "150 giây không nâng bản nào (chỉ còn bản sao chậm $slow)"
    k -n "$NS" get cluster "$DB" -o jsonpath='{.status.phase}{" | "}{.status.phaseReason}{"\n"}' >&2 || true
    k -n "$NS" get events --sort-by=.lastTimestamp 2>/dev/null | grep -i -E "quorum|failover" | tail -5 >&2 || true
    pause_end=$(now_ms)
    zone_up "$fnode"
    fdown=""
    t0=$(now_ms)
    newp=$(wait_promotion "$p" 300)
    log "bản sao nhanh trở lại; nâng ${newp:-không ai} sau $(( $(now_ms) - t0 )) ms"
  fi
  r=$(result_of "$name")
  end=$(now_ms)
  zone_up "$pnode"
  pdown=""
  if [ -n "$fdown" ]; then
    zone_up "$fnode"
    fdown=""
  fi
  echo "T-S5-2 (failoverQuorum=$quorum, $FAULT): bản chính $p và bản sao nhanh $fast mất; bản chính mới: ${newp:-không có}"
  if [ "$quorum" = true ]; then
    [ -z "$early" ] && [ "$newp" = "$fast" ] || die "không chờ đúng bản sao nhanh trở lại"
    check_no_loss "$r" recovered
    log 'khi mất hai bản'
    check_fault_writes "$name" "$pause_start" "$pause_end" paused
    log 'sau khi trả bản sao nhanh, bản chính cũ còn bị cô lập'
    check_fault_writes "$name" "$t0" "$end" writing
    echo "T-S5-2: ĐẠT"
  else
    check_no_loss "$r" || true # in số giao dịch thiếu; chủ ý gây mất dữ liệu thử
    [ "$early" = "$slow" ] || die "đối chứng chưa nâng bản sao chậm trong cửa sổ đo"
    python3 - "$r" <<'PY'
import json, sys
if json.loads(sys.argv[1])["missingAckedTx"] <= 0:
    sys.exit("T-S5-2 đối chứng: chưa quan sát được mất giao dịch đã báo thành công")
PY
    echo "T-S5-2 đối chứng: ĐÃ PHÁT HIỆN mất giao dịch đã báo thành công"
  fi
)

set_sync() { # async | q1 | q2 (q1/q2: ANY n, dataDurability required, failover quorum)
  local want n
  case "$1" in
    async)
      k -n "$NS" patch cluster "$DB" --type merge -p '{"spec":{"postgresql":{"synchronous":null}}}' >/dev/null
      want="" ;;
    q1|q2)
      n=${1#q}
      k -n "$NS" patch cluster "$DB" --type merge -p "{\"spec\":{\"postgresql\":{\"synchronous\":{\"method\":\"any\",\
\"number\":$n,\"dataDurability\":\"required\",\"failoverQuorum\":true}}}}" >/dev/null
      want="ANY $n " ;;
    *) die "set_sync async|q1|q2" ;;
  esac
  local i s
  for i in $(seq 1 60); do
    if ! s=$(timeout -k 1 5 "$CELL" psql "SHOW synchronous_standby_names" 2>/dev/null); then
      sleep 2
      continue
    fi
    if { [ -z "$want" ] && [ -z "$s" ]; } || { [ -n "$want" ] && [[ "$s" == "$want"* ]]; }; then
      log "chế độ đồng bộ $1: '${s}'"
      return
    fi
    sleep 2
  done
  die "synchronous_standby_names chưa đổi sang chế độ $1 (hiện: '$s')"
}

assert_sync_storage() {
  local required=$1 ready
  ready=$("$CELL" psql "SELECT current_setting('fsync') = 'on'
    AND current_setting('synchronous_commit') = 'on'
    AND current_setting('synchronous_standby_names') LIKE 'ANY $required (%'
    AND count(*) FILTER (WHERE state = 'streaming' AND sync_state = 'quorum' AND flush_lsn IS NOT NULL) = 2
    FROM pg_stat_replication")
  [ "$ready" = t ] || die "nghiệm thu cần ghi bền Q$required và hai bản sao đang truyền WAL"
}

# T-S5-5: thông lượng và độ trễ của Wallet Service (lane + lô) trên ô, theo chế độ đồng bộ và số client.
t_s5_5() (
  local m c r secs=${BZN_T55_SECONDS:-60} rate=${BZN_T55_RATE:-0}
  local require_slo=${BZN_T55_REQUIRE_SLO:-0} modes=${BZN_T55_MODES:-async q1 q2}
  [[ "$rate" =~ ^(0|[1-9][0-9]{0,5})$ ]] || die 'BZN_T55_RATE không hợp lệ'
  [[ "$require_slo" = 0 || "$require_slo" = 1 ]] || die 'BZN_T55_REQUIRE_SLO cần 0 hoặc 1'
  if [ "$require_slo" = 1 ]; then
    modes=${BZN_T55_MODES:-q1}
    [ "$modes" = q1 ] && [ "$rate" -ge 10000 ] || die 'nghiệm thu cần Q1 và lịch gửi ít nhất 10000 lượt/giây'
  fi
  cmd_heal
  trap 'set_sync q1' EXIT
  local -a load
  echo "T-S5-5: chế độ | mức song song | lệnh ví/giây | p50 ms | p99 ms | p99.9 ms | lỗi | thiếu"
  for m in $modes; do
    set_sync "$m"
    for c in ${BZN_T55_CLIENTS:-32 64 128}; do
      if [ "$rate" -gt 0 ]; then
        load=(--rate "$rate" --max-inflight "$c")
      else
        load=(--clients "$c")
      fi
      if [ "$require_slo" = 1 ]; then assert_sync_storage 1; fi
      r=$("$CELL" drill "t-s5-5-$m-$c" run --seconds "$secs" "${load[@]}" --lanes 8 --verify-timeout-s 300 |
        grep '^DRILL_RESULT' | sed 's/^DRILL_RESULT //')
      if [ "$require_slo" = 1 ]; then assert_sync_storage 1; fi
      python3 - "$m" "$c" "$r" "$rate" "$require_slo" <<'PY'
import json, sys
m, c, r = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])
l = r["latencyMs"]
violations = r["missingAckedTx"] + r.get("ackStateMismatches", 0) + r["balanceMismatches"] + r["invariantViolations"]
print(f"T-S5-5: {m} | {c} | {r['okPerSec']} | {l['p50']} | {l['p99']} | {l['p999']} | "
      f"{r['errors']} | {violations}")
f = r.get("fixedRate")
if int(sys.argv[4]) and (f is None or f["rate"] != int(sys.argv[4]) or f["maxInFlight"] != int(c)):
    sys.exit("Job không chạy đúng lịch yêu cầu. Hãy nạp lại ảnh với cell.sh drill-image.")
if f is not None:
    b = f["businessLatencyMs"]
    print(f"  gửi {f['rate']}/s; xong trong cửa sổ {f['businessPerSec']}/s; "
          f"p50/p99/p99.9 {b['p50']}/{b['p99']}/{b['p999']} ms; "
          f"lệnh ví trong cửa sổ {f['walletPerSec']}/s; "
          f"bỏ do quá tải {f['capacityDrops']}; lỡ lịch {f['scheduleMisses']}; "
          f"từ chối {r['rejected']}; chưa rõ {r['unresolvedAccounts']}")
    if f["offered"] != r["seconds"] * f["rate"] or f["offered"] != (
        f["started"] + f["capacityDrops"] + f["scheduleMisses"]
    ) or f["businessCompleted"] + r["rejected"] != f["started"]:
        sys.exit("Số lượt đo vòng mở không đối soát được")
if violations or r["errors"] or r["unresolvedAccounts"] or not r["okOps"]:
    sys.exit("Lượt đo không hợp lệ do có sai lệch, lỗi hoặc không ghi được")
if sys.argv[5] == "1" and (f["businessPerSec"] < 10000 or f["businessLatencyMs"]["p99"] >= 20
                           or l["p99"] >= 20 or r["rejected"]):
    sys.exit("T-S5-5 chưa đạt SLO với bản sao đồng bộ Q1")
PY
    done
  done
)

nats_js() { # lệnh nats-box
  k -n "$NS" exec nats-box -- nats --server nats://nats.bzn.svc.cluster.local:4222 "$@"
}

t_s5_3() {
  t_s5_3a
  t_s5_3b
  t_s5_3c
  t_nats
}

# Q1: ví phải xác nhận giao dịch khi một bản sao vẫn đang bị cô lập.
t_s5_3a() (
  set_quorum true
  "$CELL" mode q1 >/dev/null
  cmd_heal
  assert_sync_storage 1
  local rep rnode="" target r start end name=t-s5-3a-$FAULT
  trap 'if [ -n "$rnode" ]; then zone_up "$rnode"; fi' EXIT
  rep=$(replicas | awk '{print $1}')
  target=$(node_of "$rep")
  start_run "$name" 120
  sleep 30
  rnode=$target
  zone_down "$rnode"
  start=$(now_ms)
  sleep 60
  end=$(now_ms)
  zone_up "$rnode"
  rnode=""
  r=$(result_of "$name")
  echo "T-S5-3a (Q1, mất zone của bản sao $rep):"
  check_no_loss "$r" recovered
  check_fault_writes "$name" "$start" "$end" writing
  echo 'T-S5-3a: ĐẠT'
)

# Q1: mất zone của bản chính dưới tải, ví phải ghi lại trước khi trả zone cũ.
t_s5_3b() (
  local p pnode="" target r newp t0 promoted end name=t-s5-3b-$FAULT
  set_quorum true
  "$CELL" mode q1 >/dev/null
  cmd_heal
  assert_sync_storage 1
  p=$(primary)
  target=$(node_of "$p")
  trap 'if [ -n "$pnode" ]; then zone_up "$pnode"; fi; guard_stop' EXIT
  start_run "$name" 150
  guard_start
  sleep 30
  t0=$(now_ms)
  pnode=$target
  zone_down "$pnode"
  newp=$(wait_promotion "$p" 300)
  [ -n "$newp" ] || die "không nâng bản nào"
  promoted=$(now_ms)
  log "nâng $newp sau $((promoted - t0)) ms"
  r=$(result_of "$name")
  end=$(now_ms)
  zone_up "$pnode"
  pnode=""
  guard_stop
  echo "T-S5-3b (Q1, mất zone của bản chính $p, nâng $newp):"
  check_no_loss "$r" recovered
  check_fault_writes "$name" "$promoted" "$end" writing
  echo 'T-S5-3b: ĐẠT'
)

# Q2: mất zone của một bản sao, dừng ghi tới khi zone trở lại.
t_s5_3c() (
  local rep rnode="" r start restored end name="t-s5-3c-$FAULT"
  cmd_heal
  trap 'if [ -n "$rnode" ]; then zone_up "$rnode"; fi; "$CELL" mode q1 >/dev/null' EXIT
  "$CELL" mode q2 >/dev/null
  assert_sync_storage 2
  rep=$(replicas | awk '{print $1}')
  start_run "$name" 120
  sleep 30
  rnode=$(node_of "$rep")
  zone_down "$rnode"
  start=$(now_ms)
  sleep 45
  restored=$(now_ms)
  zone_up "$rnode"
  rnode=""
  r=$(result_of "$name")
  end=$(now_ms)
  echo "T-S5-3c (Q2, mất zone của bản sao $rep trong 45 giây):"
  check_no_loss "$r" recovered
  check_fault_writes "$name" "$start" "$restored" paused
  check_fault_writes "$name" "$restored" "$end" writing
  echo 'T-S5-3c: ĐẠT'
)

t_nats() (
  local isolated=""
  trap 'if [ -n "$isolated" ]; then zone_up "$isolated"; fi' EXIT
  if ! k -n "$NS" get pod nats-box >/dev/null 2>&1; then
    k -n "$NS" run nats-box --image="$NATS_BOX_IMAGE" --restart=Never \
      --overrides='{"spec":{"nodeSelector":{"node-role.kubernetes.io/control-plane":""},"tolerations":[{"key":"node-role.kubernetes.io/control-plane","operator":"Exists","effect":"NoSchedule"}]}}' \
      --command -- sleep infinity >/dev/null
    k -n "$NS" wait --for=condition=Ready pod/nats-box --timeout=180s >/dev/null
  fi
  nats_js stream rm DRILL -f >/dev/null 2>&1 || true
  nats_js stream add DRILL --subjects 'drill.>' --replicas 3 --storage file --defaults >/dev/null
  nats_js bench js pub sync drill.a --stream DRILL --msgs 1000 --size 128 --no-progress >/dev/null
  local leader lnode
  leader=$(nats_js stream info DRILL --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["cluster"]["leader"])')
  lnode=$(node_of "$leader")
  isolated=$lnode
  zone_down "$lnode"
  sleep 15
  nats_js bench js pub sync drill.b --stream DRILL --msgs 1000 --size 128 --no-progress >/dev/null
  local n new_leader
  read -r n new_leader <<<"$(nats_js stream info DRILL --json | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["state"]["messages"], d["cluster"]["leader"])')"
  zone_up "$lnode"
  isolated=""
  echo "T-S5-3d (NATS R3): sau khi mất zone của $leader, luồng có $n tin, leader mới: $new_leader"
  [ "$n" = 2000 ] && [ -n "$new_leader" ] && [ "$new_leader" != "$leader" ] || die "T-S5-3d không đạt"
  echo "T-S5-3d: ĐẠT"
)

# shellcheck source=versions.env
source "$D/versions.env"
case "${1:-}" in
  t-s5-1) t_s5_1 ;;
  t-s5-2) t_s5_2 true ;;
  t-s5-2-control)
    [ "$DB" != wallet-db ] || die "lượt đối chứng làm mất dữ liệu thử; hãy đặt BZN_CELL_DB thành tên cụm thử độc lập"
    t_s5_2 false ;;
  t-s5-3) t_s5_3 ;;
  t-s5-3a) t_s5_3a ;;
  t-s5-3b) t_s5_3b ;;
  t-s5-3c) t_s5_3c ;;
  t-s5-5) t_s5_5 ;;
  nats) t_nats ;;
  lag) cmd_lag ;;
  heal) cmd_heal ;;
  *) sed -n '2,24p' "$0" >&2; exit 2 ;;
esac
