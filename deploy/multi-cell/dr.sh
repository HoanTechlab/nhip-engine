#!/usr/bin/env bash
# Bản sao bất đồng bộ và cổng nhận cược của lab P2.
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "$0")/../.." && pwd -P)"
cd "$root"
source deploy/multi-cell/versions.env
state="$(realpath -m "$root/local/two-cells")"
network=bzn-mc-net
source_db="$(deploy/multi-cell/postgres.sh primary)"
standby=bzn-mc-db-dr
watch=bzn-mc-dr-watch

function fail() { printf 'DR lab: %s\n' "$*" >&2; exit 1; }

function verify() {
    [[ "$(docker inspect -f '{{index .Config.Labels "bzn.multi-cell"}}' "$1")" == local ]] || fail 'Container ngoài lab'
}

function sql() {
    local db="$1"
    shift
    verify "$db"
    timeout -k 1 6 docker exec -i "$db" psql -X -qAt -v ON_ERROR_STOP=1 -U bzn -d journal "$@"
}

function start() {
    [[ ! -e "$state/postgres-failover" && -s "$state/postgres-primary" ]] || fail 'Chưa có bản chính được xác nhận'
    [[ "$(docker network inspect -f '{{index .Labels "bzn.multi-cell"}}' "$network")" == local ]] || fail 'Mạng ngoài lab'
    [[ "$(sql "$source_db" -c "SELECT NOT pg_is_in_recovery() AND to_regclass('dr_heartbeat') IS NOT NULL")" == t ]] \
        || fail 'Cần chạy lab.sh up để áp migration journal'
    if ! docker container inspect "$standby" >/dev/null 2>&1; then
        docker volume create --label bzn.multi-cell=local bzn-mc-pg-dr >/dev/null
        docker run -d --name "$standby" --label bzn.multi-cell=local --network "$network"             --log-opt max-size=2m --log-opt max-file=2             -e "BZN_SOURCE=$source_db" -e BZN_REPLICA_NAME=mc_dr -e BZN_SYNC=             --mount "type=bind,src=$state/pg-password,dst=/run/bzn-password,readonly"             --mount "type=bind,src=$root/deploy/multi-cell/pg-standby.sh,dst=/run/bzn-standby,readonly"             -v bzn-mc-pg-dr:/var/lib/postgresql --entrypoint bash "$POSTGRES_IMAGE" /run/bzn-standby >/dev/null
    else
        verify "$standby"
        docker start "$standby" >/dev/null
        sql "$standby" -c "ALTER SYSTEM SET primary_conninfo='host=$source_db port=5432 user=bzn passfile=/run/bzn-pgpass application_name=mc_dr'"
        sql "$standby" -c 'SELECT pg_reload_conf()' >/dev/null
    fi
    for _ in $(seq 1 35); do
        if [[ "$(sql "$source_db" -c "SELECT count(*) FROM pg_stat_replication WHERE application_name='mc_dr' AND state='streaming' AND sync_state='async'")" == 1 ]]; then
            if docker container inspect "$watch" >/dev/null 2>&1; then
                verify "$watch"
                docker start "$watch" >/dev/null
            else
                docker run -d --name "$watch" --label bzn.multi-cell=local --network "$network"                     --log-opt max-size=1m --log-opt max-file=2                     -e BZN_DR_PRIMARY_HOSTS=bzn-mc-db,bzn-mc-db-r1,bzn-mc-db-r2 -e "BZN_DR_STANDBY=$standby"                     --mount "type=bind,src=$state/pg-password,dst=/run/bzn-password,readonly"                     --mount "type=bind,src=$root/deploy/multi-cell/dr-watch.sh,dst=/run/bzn-dr-watch,readonly"                     --entrypoint bash "$POSTGRES_IMAGE" /run/bzn-dr-watch >/dev/null
            fi
            return
        fi
        sleep 1
    done
    fail 'Bản sao chưa truyền WAL bất đồng bộ'
}

case "${1:-}" in
    status)
        sql "$source_db" -c "SELECT bzn_dr_admission_state(), coalesce((SELECT ceil(1000*extract(epoch FROM
            (clock_timestamp()-replayed_at)))::bigint::text FROM dr_admission), 'missing')"
        exit ;;
esac
exec 9>"$state/postgres.lock"
flock -n 9 || fail 'Đang có thao tác PostgreSQL khác'
case "${1:-}" in
    up) start ;;
    enable)
        [[ "${2:-}" =~ ^[1-9][0-9]{0,5}$ ]] || fail 'Cần ngân sách nguyên dương cho mỗi giây'
        sql "$source_db" -c "INSERT INTO dr_admission(reduced_bets_per_second) VALUES ($2)
            ON CONFLICT (singleton) DO UPDATE SET reduced_bets_per_second=excluded.reduced_bets_per_second,
                approved=false, healthy_since=NULL WHERE dr_admission.reduced_bets_per_second <> excluded.reduced_bets_per_second" ;;
    approve) [[ "$(sql "$source_db" -c 'SELECT bzn_dr_approve()')" == t ]] || fail 'Chưa đủ số đo mới ổn định để mở cổng' ;;
    disable) sql "$source_db" -c 'DELETE FROM dr_admission; DELETE FROM dr_admission_budget' ;;
    pause-replay) sql "$standby" -c 'SELECT pg_wal_replay_pause()' ;;
    resume-replay) sql "$standby" -c 'SELECT pg_wal_replay_resume()' ;;
    stop-monitor) verify "$watch"; docker stop -t 1 "$watch" >/dev/null ;;
    start-monitor) verify "$watch"; docker start "$watch" >/dev/null ;;
    *) fail 'Dùng dr.sh {up|enable N|status|approve|disable|pause-replay|resume-replay|stop-monitor|start-monitor}' ;;
esac
