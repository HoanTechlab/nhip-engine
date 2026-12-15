#!/bin/bash
# Đo ví trên một PostgreSQL chính + hai bản sao, chỉ trong mạng Docker nội bộ. Không phải cụm chuyển dự phòng.
#   ./bench.sh image expiry-base               Dựng ảnh ví từ mã nguồn hiện tại (chạy trước khi sửa ứng viên).
#   ./bench.sh up                              Dựng cụm Q1 mới, không mở cổng host.
#   ./bench.sh run expiry-opt 128 60 16         [giây=60] [số làn=8]; DB mới, log trong local/wallet-replication.
#   ./bench.sh run expiry-opt 512 60 8 10000    vòng mở: 10.000 lượt bắt đầu/giây, tối đa 512 lượt đồng thời.
#   ./bench.sh profile expiry-opt 128 35 8      Lượt riêng ghi JFR và lấy mẫu chờ PostgreSQL; không dùng để so tải.
#   ./bench.sh psql perf_... 'SELECT ...'        Đọc số đo hoặc kế hoạch truy vấn trên DB thử.
#   ./bench.sh down                            Dừng cụm thử, giữ log và các thư mục WAL gắn riêng.
# BZN_PERF_WAL_DIR trỏ tới một thư mục thử riêng. BZN_PERF_WAL_LAYOUT chọn all, primary, r1 hoặc primary-r1.
# BZN_PERF_WAL_SYNC_METHOD và BZN_PERF_REPLICA_WAL_SYNC_METHOD chọn cách ghi WAL bền. BZN_PERF_DIRECT_WAL=1 thử I/O trực tiếp.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../../.." && pwd)
STATE="$ROOT/local/wallet-replication"
LABEL=io.bzn.wallet-replication
NET=bzn-wallet-perf-net
PRIMARY=bzn-wallet-perf-primary
PG='postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328'
DRILL_DIR="$ROOT/deploy/cell-local"
# shellcheck source=../../../../deploy/cell-local/versions.env
source "$DRILL_DIR/versions.env"
# shellcheck source=profile.sh
source "$(dirname "$0")/profile.sh"

log() { printf '[wallet-perf %s] %s\n' "$(date -u +%T)" "$*" >&2; }
die() { log "LỖI: $*"; exit 1; }
psql_in() { docker exec "$PRIMARY" psql -U bzn -d "$1" -XAtq -v ON_ERROR_STOP=1 -c "$2"; }

tag_ok() { [[ "$1" =~ ^[a-z0-9][a-z0-9-]{0,24}$ ]] || die "tên ảnh không hợp lệ"; }

image() (
  local tag=${1:?tên ảnh} ctx
  tag_ok "$tag"
  cd "$ROOT"
  ./gradlew -q :server:services:wallet:drillDist
  ctx=$(mktemp -d)
  trap 'rm -rf "$ctx"' EXIT
  cp -r server/services/wallet/build/drill/lib "$ctx/lib"
  docker build --build-arg "JRE_IMAGE=$JRE_IMAGE" -t "bzn/cell-drill:$tag" -f "$DRILL_DIR/drill/Dockerfile" "$ctx"
)

safe_net() {
  [ "$(docker network inspect -f '{{.Internal}} {{ index .Labels "io.bzn.wallet-replication" }}' "$NET")" = 'true true' ] ||
    die "mạng hiện tại không phải mạng nội bộ của bộ đo"
}

ready() {
  local want=${1:-} end=$((SECONDS + 100)) found
  while :; do
    found=$(psql_in bzn "SELECT count(*) FROM pg_stat_replication WHERE state = 'streaming' $want" 2>/dev/null) || found=''
    [ "$found" != '2' ] || return 0
    [ "$SECONDS" -lt "$end" ] || die "không đủ hai bản sao streaming; đọc log container của bộ đo"
    sleep 1
  done
}

up() {
  local pwd subnet name i wal_root="" layout=${BZN_PERF_WAL_LAYOUT:-all}
  local sync_method=${BZN_PERF_WAL_SYNC_METHOD:-fdatasync}
  local replica_method=${BZN_PERF_REPLICA_WAL_SYNC_METHOD:-$sync_method}
  local -a primary_wal=() replica_wal=() direct=()
  case "$layout" in all|primary|r1|primary-r1) ;; *) die 'BZN_PERF_WAL_LAYOUT không hợp lệ' ;; esac
  case "$sync_method" in fdatasync|open_datasync) ;; *) die 'cách ghi WAL thử không hợp lệ' ;; esac
  case "$replica_method" in fdatasync|open_datasync) ;; *) die 'cách ghi WAL thử của bản sao không hợp lệ' ;; esac
  umask 077
  mkdir -p "$STATE/runs"
  docker network inspect "$NET" >/dev/null 2>&1 && die "mạng bộ đo đã tồn tại; không ghi đè"
  if [ -n "${BZN_PERF_WAL_DIR:-}" ]; then
    wal_root=$(realpath -e "$BZN_PERF_WAL_DIR")
    [[ -d "$wal_root" && "$wal_root" != *,* ]] || die 'thư mục WAL không hợp lệ'
    if [ "$layout" != r1 ]; then
      mkdir "$wal_root/primary"
      primary_wal=(--mount "type=bind,src=$wal_root/primary,dst=/wal" -e POSTGRES_INITDB_WALDIR=/wal)
    fi
    if [ "$layout" != primary ]; then mkdir "$wal_root/r1"; fi
    if [ "$layout" = all ]; then mkdir "$wal_root/r2"; fi
  fi
  if [ "${BZN_PERF_DIRECT_WAL:-0}" = 1 ]; then
    direct=(-c debug_io_direct=wal)
  fi
  pwd=$(openssl rand -hex 16)
  printf '%s\n' "$pwd" > "$STATE/password"
  docker network create --internal --label "$LABEL=true" "$NET" >/dev/null
  subnet=$(docker network inspect -f '{{(index .IPAM.Config 0).Subnet}}' "$NET")
  log 'dựng bản chính (không mở cổng host)'
  docker run --pull=never -d --rm --name "$PRIMARY" --network "$NET" --label "$LABEL=true" --memory 768m \
    --shm-size 256m "${primary_wal[@]}" -e POSTGRES_USER=bzn -e POSTGRES_DB=bzn -e "POSTGRES_PASSWORD=$pwd" "$PG" \
    -c shared_buffers=128MB -c max_connections=120 -c wal_log_hints=on \
    -c fsync=on -c synchronous_commit=on -c "wal_sync_method=$sync_method" "${direct[@]}" >/dev/null
  local end=$((SECONDS + 60))
  until docker exec "$PRIMARY" pg_isready -h 127.0.0.1 -U bzn -d bzn >/dev/null 2>&1; do
    [ "$SECONDS" -lt "$end" ] || die 'bản chính chưa nghe TCP'
    sleep 1
  done
  docker exec "$PRIMARY" sh -c 'printf "host replication bzn %s scram-sha-256\n" "$1" >> "$PGDATA/pg_hba.conf"' sh "$subnet"
  psql_in bzn 'SELECT pg_reload_conf()' >/dev/null
  for i in 1 2; do
    name=bzn-wallet-perf-r$i
    log "tạo bản sao $i"
    replica_wal=()
    if [ -n "$wal_root" ] && { [ "$layout" = all ] || { [ "$layout" != primary ] && [ "$i" = 1 ]; }; }; then
      replica_wal=(--mount "type=bind,src=$wal_root/r$i,dst=/wal")
    fi
    docker run --pull=never -d --rm --name "$name" --network "$NET" --label "$LABEL=true" --memory 768m \
      --shm-size 256m "${replica_wal[@]}" -e "PGPASSWORD=$pwd" -e "BZN_PRIMARY=$PRIMARY" -e "BZN_REPLICA=r$i" \
      -e "BZN_PERF_WAL_SYNC_METHOD=$replica_method" \
      --entrypoint bash "$PG" -ceu '
      install -d -m 0700 -o postgres -g postgres "$PGDATA"
      wal_args=()
      if [ -d /wal ]; then
        install -d -m 0700 -o postgres -g postgres /wal
        wal_args=(--waldir=/wal)
      fi
      gosu postgres pg_basebackup -d "host=$BZN_PRIMARY user=bzn application_name=$BZN_REPLICA" -D "$PGDATA" \
        -X stream -R "${wal_args[@]}"
      exec gosu postgres postgres -D "$PGDATA" -c shared_buffers=128MB -c max_connections=120 -c fsync=on \
        -c "wal_sync_method=$BZN_PERF_WAL_SYNC_METHOD"
    ' >/dev/null
  done
  ready ''
  psql_in bzn "ALTER SYSTEM SET synchronous_standby_names TO 'ANY 1 (r1,r2)'"
  psql_in bzn 'SELECT pg_reload_conf()' >/dev/null
  ready "AND sync_state = 'quorum'"
  log 'cụm có hai bản sao; Q1 đã bật'
}

run() {
  local tag=${1:?ảnh đo} clients=${2:?số máy khách} seconds=${3:-60} lanes=${4:-8} rate=${5:-0} db pwd config
  tag_ok "$tag"
  [[ "$clients" =~ ^[1-9][0-9]{0,2}$ && "$seconds" =~ ^[1-9][0-9]{0,3}$ ]] || die 'số máy khách/thời gian không hợp lệ'
  [[ "$lanes" =~ ^[1-9][0-9]?$ ]] && [ "$lanes" -le 64 ] || die 'số làn phải từ 1 đến 64'
  [[ "$rate" =~ ^(0|[1-9][0-9]{0,5})$ ]] || die 'tốc độ gửi không hợp lệ'
  (( seconds <= 7200 && rate * seconds <= 100000000 && (rate > 0 || seconds <= 999) )) ||
    die 'tối đa 100 triệu lượt trong 7200 giây theo lịch hoặc 999 giây vòng kín'
  if [ "${BZN_PROFILE_WAITS:-0}" = 1 ] && [ "$rate" -ne 0 ]; then
    die 'lượt chẩn đoán dùng chế độ vòng kín'
  fi
  safe_net
  ready "AND sync_state = 'quorum'"
  config=$(psql_in bzn "SELECT current_setting('fsync')||'/'||current_setting('synchronous_commit')||'/'||current_setting('synchronous_standby_names')")
  [ "$config" = 'on/on/ANY 1 (r1,r2)' ] || die "cấu hình không phải Q1 ghi bền: $config"
  read -r pwd < "$STATE/password"
  db=perf_${tag//-/_}_${clients}_l${lanes}_$(date +%s%N)
  psql_in bzn "CREATE DATABASE $db OWNER bzn"
  local -a job=(--pull=never --network "$NET" --label "$LABEL=true" --memory 1g
    -e "BZN_JDBC_URL=jdbc:postgresql://$PRIMARY:5432/$db?user=bzn&password=$pwd")
  if [ -n "${BZN_PERF_JAVA_OPTS:-}" ]; then
    job+=(-e "JAVA_TOOL_OPTIONS=$BZN_PERF_JAVA_OPTS")
  fi
  job+=("bzn/cell-drill:$tag")
  local -a load=(run --seconds "$seconds" --lanes "$lanes" --verify-timeout-s 120)
  if [ "$rate" -gt 0 ]; then
    load+=(--rate "$rate" --max-inflight "$clients")
  else
    load+=(--clients "$clients")
  fi
  log "$tag: dựng dữ liệu $db"
  docker run --rm "${job[@]}" setup --players 20000 > "$STATE/runs/$db.setup.log" 2>&1 ||
    { tail -20 "$STATE/runs/$db.setup.log" >&2; exit 1; }
  log "$tag: $seconds giây, $lanes làn xử lý ví, mức song song $clients, tốc độ gửi $rate (0 = vòng kín)"
  if [ "${BZN_PROFILE_WAITS:-0}" = 1 ]; then
    profile_run "$db" "$seconds" "${job[@]}" "${load[@]}" ||
      { tail -20 "$STATE/runs/$db.log" >&2; die 'lượt chẩn đoán thất bại'; }
  else
    docker run --rm "${job[@]}" "${load[@]}" > "$STATE/runs/$db.log" 2>&1 ||
      { tail -20 "$STATE/runs/$db.log" >&2; exit 1; }
  fi
  grep -E '^DRILL_(RESULT|METRICS) ' "$STATE/runs/$db.log"
  python3 - "$STATE/runs/$db.log" "$rate" "$clients" <<'PY'
import json, sys
with open(sys.argv[1]) as lines:
    r = json.loads(next(line.removeprefix('DRILL_RESULT ') for line in lines if line.startswith('DRILL_RESULT ')))
fields = ('errors', 'missingAckedTx', 'ackStateMismatches', 'balanceMismatches', 'unresolvedAccounts',
          'invariantViolations')
bad = {field: r.get(field, 0) for field in fields if r.get(field, 0)}
if bad or r['okOps'] == 0:
    sys.exit(f'Lượt đo không hợp lệ: {bad}, okOps={r["okOps"]}')
f = r.get("fixedRate")
rate, concurrency = map(int, sys.argv[2:])
if rate and (f is None or f["rate"] != rate or f["maxInFlight"] != concurrency):
    sys.exit("Ảnh đo không chạy đúng lịch yêu cầu. Hãy dựng lại ảnh với bench.sh image.")
if f is not None:
    if f["offered"] != r["seconds"] * f["rate"] or f["offered"] != (
        f["started"] + f["capacityDrops"] + f["scheduleMisses"]
    ) or f["businessCompleted"] + r["rejected"] != f["started"]:
        sys.exit("Số lượt đo vòng mở không đối soát được")
PY
  log "$db kết thúc"
}

case "${1:-}" in
  image) shift; image "$@" ;;
  up) up ;;
  run) shift; BZN_PROFILE_WAITS=0 run "$@" ;;
  profile) shift; BZN_PROFILE_WAITS=1 run "$@" ;;
  psql) [[ "${2:-}" =~ ^perf_[a-z0-9_]{1,58}$ ]] || die 'chỉ cho phép DB perf_...'; safe_net; psql_in "$2" "${3:?SQL}" ;;
  down)
    safe_net
    mapfile -t containers < <(docker ps -q --filter "network=$NET" --filter "label=$LABEL=true")
    if [ "${#containers[@]}" -gt 0 ]; then docker stop "${containers[@]}" >/dev/null; fi
    docker network rm "$NET" >/dev/null
    rm -f "$STATE/password"
    ;;
  *) sed -n '2,8p' "$0" >&2; exit 2 ;;
esac
