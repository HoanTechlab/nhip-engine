#!/bin/bash
# Wallet betWin benchmark, one database per invocation, durable configuration.
# usage: JDK_HOME=<jdk17+> ./matrix.sh mysql|pg
# env:   BENCH_PROFILE=full|quick (default full), BENCH_SECONDS (default 15), BENCH_WARMUP (default 3),
#        MYSQL_IMAGE (default mysql:8.4), PG_IMAGE (default postgres:18.7)
# exit:  0 only if every run produced a result line with errors=0 and invariant=OK, the durable configuration was
#        verified, and the serial run shows at least one log sync per commit; non-zero otherwise.
set -uo pipefail
DB=${1:-}
case "$DB" in mysql|pg) ;; *) echo "usage: $0 mysql|pg" >&2; exit 2;; esac
D=$(cd "$(dirname "$0")" && pwd); cd "$D" || exit 2
die(){ echo "FATAL: $*" >&2; [ -n "${OUT:-}" ] && echo "FATAL: $*" >> "$OUT"; exit 1; }

PROFILE=${BENCH_PROFILE:-full}; SECS=${BENCH_SECONDS:-15}; WARM=${BENCH_WARMUP:-3}
MYSQL_IMAGE=${MYSQL_IMAGE:-mysql:8.4}; PG_IMAGE=${PG_IMAGE:-postgres:18.7}
IMAGE=$([ "$DB" = mysql ] && echo "$MYSQL_IMAGE" || echo "$PG_IMAGE")
JDK=$(readlink -f "${JDK_HOME:?set JDK_HOME to a JDK 17+ directory}") || exit 2
SCHEMA=$([ "$DB" = mysql ] && echo mysql_schema.sql || echo pg_schema.sql)
JAR=$([ "$DB" = mysql ] && echo mysql.jar || echo pg.jar)
[ -x "$JDK/bin/java" ] || die "no java in $JDK"
[ -s "$SCHEMA" ] || die "missing schema file $SCHEMA (is it tracked in Git?)"
[ -f classes/Bench.class ] || die "classes/Bench.class missing (see README: javac -d classes Bench.java)"
[ -f "classes/$JAR" ] || die "classes/$JAR missing (see README)"
[ "$(head -c 2 "classes/$JAR")" = PK ] || die "classes/$JAR is not a JAR (Git LFS pointer?); download it as the README says"

[ -f .pw ] || { head -c 18 /dev/urandom | base64 | tr -dc A-Za-z0-9 | head -c 20 > .pw; chmod 600 .pw; }
PW=$(cat .pw)
mkdir -p results
RUN_ID=$(date -u +%Y%m%d%H%M%S)-$$
NAME=bzn-bench-$DB-$RUN_ID; VOL=$NAME-data; OUT=results/${DB}_${PROFILE}_$RUN_ID.txt; : > "$OUT"
cleanup(){ docker rm -f "$NAME" >/dev/null 2>&1; docker volume rm "$VOL" >/dev/null 2>&1; }
trap cleanup EXIT
log(){ echo "$*" | tee -a "$OUT"; }
FAILS=0
log "start $(date -u +%FT%TZ) db=$DB profile=$PROFILE secs=$SECS warmup=$WARM load: $(cut -d' ' -f1-3 /proc/loadavg)"

if [ "$DB" = mysql ]; then
  docker run -d --name "$NAME" --network none --cpus=4 --memory=4g -v "$VOL":/var/lib/mysql -e MYSQL_ROOT_PASSWORD="$PW" \
    "$MYSQL_IMAGE" --innodb-buffer-pool-size=2G --innodb-redo-log-capacity=2G --max-connections=500 --skip-name-resolve \
    >/dev/null || die "cannot start $MYSQL_IMAGE"
  ok=0; for i in $(seq 1 90); do docker exec "$NAME" mysqladmin -uroot -p"$PW" ping 2>/dev/null | grep -q alive && { ok=1; break; }; sleep 2; done
  [ $ok = 1 ] || die "mysql did not become ready"; sleep 3
  q(){ docker exec "$NAME" mysql -uroot -p"$PW" -N -e "$1" 2>/dev/null; }
  docker exec -i "$NAME" mysql -uroot -p"$PW" < "$SCHEMA" 2>>"$OUT" || die "schema load failed"
  cfg=$(q 'SELECT @@innodb_flush_log_at_trx_commit, @@sync_binlog, @@log_bin' | tr '\t' ' ') || die "config query failed"
  [ "$cfg" = "1 1 1" ] || die "not durable: flush_log_at_trx_commit sync_binlog log_bin = $cfg"
  log "config: $(q 'SELECT @@version') flush_log_at_trx_commit=1 sync_binlog=1 log_bin=1 | cmdline: $(docker exec "$NAME" sh -c 'tr "\0" " " </proc/1/cmdline')"
  # sync = Innodb_os_log_fsyncs (redo fsyncs, exact). binlog_misc = performance_schema COUNT_MISC of the binlog file:
  # it mixes open/close/seek/sync, so it is reported for information only and never counted as fsync.
  stats(){ q "SELECT (SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME='Innodb_os_log_fsyncs'), (SELECT COUNT_MISC FROM performance_schema.file_summary_by_event_name WHERE EVENT_NAME='wait/io/file/sql/binlog'), (SELECT COALESCE(MAX(id),0) FROM w.ledger_entry)"; }
  SYNC_NAME=redo_fsyncs
  URL="jdbc:mysql://127.0.0.1:3306/w?useSSL=false&allowPublicKeyRetrieval=true&useServerPrepStmts=true&cachePrepStmts=true"; USR=root
else
  docker run -d --name "$NAME" --network none --cpus=4 --memory=4g --shm-size=1g -v "$VOL":/var/lib/postgresql \
    -e POSTGRES_PASSWORD="$PW" -e POSTGRES_DB=w "$PG_IMAGE" \
    -c shared_buffers=2GB -c max_wal_size=4GB -c max_connections=300 -c synchronous_commit=on -c fsync=on >/dev/null \
    || die "cannot start $PG_IMAGE"
  ok=0; for i in $(seq 1 90); do docker exec "$NAME" pg_isready -U postgres -d w >/dev/null 2>&1 && { ok=1; break; }; sleep 2; done
  [ $ok = 1 ] || die "postgres did not become ready"; sleep 5
  q(){ docker exec "$NAME" psql -U postgres -d w -At -F' ' -c "$1"; }
  docker exec -i "$NAME" psql -q -U postgres -d w -v ON_ERROR_STOP=1 < "$SCHEMA" 2>>"$OUT" || die "schema load failed"
  cfg="$(q 'SHOW synchronous_commit') $(q 'SHOW fsync')"
  [ "$cfg" = "on on" ] || die "not durable: synchronous_commit fsync = $cfg"
  log "config: $(q 'SELECT version()' | cut -c1-16) synchronous_commit=on fsync=on wal_sync_method=$(q 'SHOW wal_sync_method') | cmdline: $(docker exec "$NAME" sh -c 'tr "\0" " " </proc/1/cmdline')"
  # Số lần fsync WAL: PostgreSQL 18 chuyển thống kê I/O của WAL sang pg_stat_io (object = 'wal');
  # bản 17 trở về trước dùng pg_stat_wal.wal_sync.
  if [ "$(q 'SHOW server_version_num')" -ge 180000 ]; then
    WAL_SYNCS="(SELECT COALESCE(sum(fsyncs),0)::bigint FROM pg_stat_io WHERE object = 'wal')"
  else
    WAL_SYNCS="(SELECT wal_sync FROM pg_stat_wal)"
  fi
  stats(){ q "SELECT $WAL_SYNCS, 0, (SELECT COALESCE(MAX(id),0) FROM ledger_entry)"; }
  SYNC_NAME=wal_syncs
  URL="jdbc:postgresql://127.0.0.1:5432/w?prepareThreshold=1"; USR=postgres
fi

run(){ # users threads label mode [serial-check]
  local b a r
  b=($(stats)) || die "cannot read database statistics before run $3"
  local raw
  raw=$(timeout $((SECS + WARM + 120)) docker run --rm --network container:"$NAME" --cpus=3 -v "$JDK":/jdk:ro -v "$D/classes":/h:ro \
      --entrypoint /jdk/bin/java "$IMAGE" -cp "/h:/h/$JAR" Bench "$DB" "$URL" "$USR" "$PW" "$1" "$2" "$SECS" "$WARM" "$3" "$4" 2>&1)
  r=$(echo "$raw" | grep "db=")
  a=($(stats)) || die "cannot read database statistics after run $3"
  local syncs=$(( ${a[0]:-0} - ${b[0]:-0} )) misc=$(( ${a[1]:-0} - ${b[1]:-0} )) commits=$(( ${a[2]:-0} - ${b[2]:-0} ))
  local extra="$SYNC_NAME=$syncs commits=$commits"; [ "$DB" = mysql ] && extra="$extra binlog_misc_ops=$misc"
  if [ -z "$r" ]; then
    log "RUN FAILED $3 users=$1 threads=$2 | $extra"
    echo "$raw" | grep -v -i password | tail -n 8 | sed 's/^/    client: /' | tee -a "$OUT"
    FAILS=$((FAILS + 1)); return
  fi
  local verdict=OK
  echo "$r" | grep -q "errors=0 " || verdict="FAIL(errors)"
  echo "$r" | grep -q "invariant=OK" || verdict="FAIL(invariant)"
  if [ "$commits" -le 0 ]; then verdict="FAIL(commits=0: statistics not read)"; fi
  if [ "${5:-}" = serial-check ] && [ "$syncs" -lt "$commits" ]; then verdict="FAIL($SYNC_NAME<commits: not durable per commit)"; fi
  [ "$verdict" = OK ] || FAILS=$((FAILS + 1))
  log "$r | $extra | $verdict"
}

run 1 1 serial client serial-check
if [ "$PROFILE" = quick ]; then
  run 100000 64 spread client
else
  run 100000 16 spread client
  for i in 1 2 3; do run 100000 64 spread client; done
  for i in 1 2 3; do run 100000 256 spread client; done
  run 100 64 hot100 client
  run 1 16 one-user client
  run 100000 64 spread proc
fi
log "end $(date -u +%FT%TZ) failures=$FAILS"
[ "$FAILS" -eq 0 ] || exit 1
