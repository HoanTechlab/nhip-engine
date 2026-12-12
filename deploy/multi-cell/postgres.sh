#!/usr/bin/env bash
# Điều phối diễn tập PostgreSQL cấp vùng của hai ô KVM trên một máy.
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "$0")/../.." && pwd -P)"
cd "$root"
source deploy/multi-cell/versions.env
state="$(realpath -m "$root/local/two-cells")"
network=bzn-mc-net
primary_file="$state/postgres-primary"
pending="$state/postgres-failover"
nodes=(bzn-mc-db bzn-mc-db-r1 bzn-mc-db-r2)
sync_names='ANY 1 (mc_a, mc_b, mc_c)'

function die() { printf 'PostgreSQL lab: %s\n' "$*" >&2; exit 1; }

function primary() {
    if [[ -s "$primary_file" ]]; then
        cat "$primary_file"
    else
        printf '%s\n' bzn-mc-db
    fi
}

function application_name() {
    case "$1" in
        bzn-mc-db) printf 'mc_a' ;;
        bzn-mc-db-r1) printf 'mc_b' ;;
        bzn-mc-db-r2) printf 'mc_c' ;;
        *) die 'Tên PostgreSQL ngoài lab' ;;
    esac
}

function check_node() {
    application_name "$1" >/dev/null
    [[ "$(docker inspect -f '{{index .Config.Labels "bzn.multi-cell"}} {{.HostConfig.RestartPolicy.Name}}' "$1")" == 'local no' ]] \
        || die "Container không thuộc lab hoặc có tự khởi động: $1"
}

function sql() {
    local server="$1"
    shift
    timeout -k 1 10 docker exec -i "$server" psql -X -v ON_ERROR_STOP=1 -U bzn -d postgres -At "$@"
}

function ip() {
    check_node "$1"
    docker inspect -f '{{with index .NetworkSettings.Networks "bzn-mc-net"}}{{.IPAddress}}{{end}}' "$1"
}

function write_state() {
    local file="$1"
    shift
    printf '%s\n' "$@" > "$file.tmp"
    chmod 600 "$file.tmp"
    mv "$file.tmp" "$file"
}

function wait_sql() {
    local server="$1" statement="$2" expected="$3"
    for _ in $(seq 1 45); do
        if [[ "$(sql "$server" -c "$statement" 2>/dev/null || true)" == "$expected" ]]; then
            return
        fi
        sleep 1
    done
    docker logs --tail 15 "$server" >&2
    die "Chưa đủ điều kiện ở $server"
}

function clone_standby() {
    local server="$1" source="$2" name volume
    name="$(application_name "$server")"
    volume="bzn-mc-pg-$name-$(date +%s%N)"
    docker volume create --label bzn.multi-cell=local "$volume" >/dev/null
    docker run -d --name "$server" --label bzn.multi-cell=local --network "$network" \
        -e "BZN_SOURCE=$source" -e "BZN_REPLICA_NAME=$name" -e "BZN_SYNC=$sync_names" \
        --mount "type=bind,src=$state/pg-password,dst=/run/bzn-password,readonly" \
        --mount "type=bind,src=$root/deploy/multi-cell/pg-standby.sh,dst=/run/bzn-standby,readonly" \
        -v "$volume:/var/lib/postgresql" --entrypoint bash "$POSTGRES_IMAGE" /run/bzn-standby >/dev/null
}

function prepare() {
    local source="$1" cidr rule server database
    [[ "$(docker network inspect -f '{{index .Labels "bzn.multi-cell"}}' "$network")" == local ]] || die 'Mạng ngoài lab'
    if ! docker container inspect "$source" >/dev/null 2>&1; then
        [[ "$source" == bzn-mc-db && ! -s "$primary_file" ]] || die 'Thiếu container bản chính đã xác nhận'
        docker volume create --label bzn.multi-cell=local bzn-mc-pg >/dev/null
        docker run -d --name "$source" --label bzn.multi-cell=local --network "$network" \
            -e POSTGRES_USER=bzn -e POSTGRES_DB=ledger -e POSTGRES_PASSWORD_FILE=/run/bzn-password \
            --mount "type=bind,src=$state/pg-password,dst=/run/bzn-password,readonly" \
            -v bzn-mc-pg:/var/lib/postgresql "$POSTGRES_IMAGE" >/dev/null
    fi
    check_node "$source"
    [[ "$(docker inspect -f '{{if index .NetworkSettings.Networks "bzn-mc-net"}}joined{{end}}' "$source")" == joined ]] \
        || die 'Bản chính đang tách mạng'
    docker start "$source" >/dev/null
    for _ in $(seq 1 30); do
        if docker exec "$source" pg_isready -h 127.0.0.1 -q -U bzn -d ledger; then break; fi
        sleep 1
    done
    docker exec "$source" pg_isready -h 127.0.0.1 -q -U bzn -d ledger || die 'PostgreSQL chưa lắng nghe TCP'
    wait_sql "$source" 'SELECT NOT pg_is_in_recovery()' t
    for database in journal identity; do
        if [[ "$(sql "$source" -c "SELECT count(*) FROM pg_database WHERE datname='$database'")" == 0 ]]; then
            docker exec "$source" createdb -U bzn "$database"
        fi
    done
    cidr="$(docker network inspect -f '{{(index .IPAM.Config 0).Subnet}}' "$network")"
    rule="host replication bzn $cidr scram-sha-256"
    docker exec -u postgres "$source" bash -ec 'grep -Fqx "$1" "$PGDATA/pg_hba.conf" || printf "%s\n" "$1" >> "$PGDATA/pg_hba.conf"' bash "$rule"
    sql "$source" -c "ALTER SYSTEM SET wal_keep_size='128MB'" >/dev/null
    sql "$source" -c 'SELECT pg_reload_conf()' >/dev/null
    for server in "${nodes[@]}"; do
        [[ "$server" != "$source" ]] || continue
        if ! docker container inspect "$server" >/dev/null 2>&1; then
            clone_standby "$server" "$source"
        fi
        check_node "$server"
        [[ "$(docker inspect -f '{{if index .NetworkSettings.Networks "bzn-mc-net"}}joined{{end}}' "$server")" == joined ]] \
            || die "Bản sao còn tách mạng: $server"
        docker start "$server" >/dev/null
        wait_sql "$server" "SELECT count(*) FROM pg_stat_wal_receiver WHERE status='streaming' AND sender_host='$source'" 1
    done
    sql "$source" -c "ALTER SYSTEM SET synchronous_standby_names='$sync_names'" >/dev/null
    sql "$source" -c 'SELECT pg_reload_conf()' >/dev/null
    wait_sql "$source" "SELECT count(*) FROM pg_stat_replication WHERE state='streaming' AND sync_state='quorum'" 2
    write_state "$primary_file" "$source"
}

function validate_voter() {
    local server="$1" source="$2" identity="$3" timeline="$4" replica_identity
    check_node "$server"
    replica_identity="$(sql "$server" -c 'SELECT system_identifier FROM pg_control_system()')" \
        || die "Không đọc được bằng chứng WAL của $server"
    [[ "$replica_identity" == "$identity" ]] || die "Bản sao ngoài cụm: $server"
    [[ "$(sql "$server" -c "SELECT pg_is_in_recovery() AND current_setting('fsync')='on' AND NOT pg_is_wal_replay_paused()
        AND EXISTS(SELECT 1 FROM pg_stat_wal_receiver WHERE status='streaming'
                   AND sender_host='$source' AND received_tli=$timeline)")" == t ]] \
        || die "Thiếu bằng chứng về timeline và WAL tại $server"
}

function fenced() {
    check_node "$1"
    [[ "$(docker inspect -f '{{.State.Running}} {{if index .NetworkSettings.Networks "bzn-mc-net"}}joined{{else}}detached{{end}}' "$1")" == 'false detached' ]]
}

function choose_target() {
    local first="$1" second="$2" a b
    a="$(sql "$first" -c 'SELECT pg_last_wal_receive_lsn()')"
    b="$(sql "$second" -c 'SELECT pg_last_wal_receive_lsn()')"
    [[ "$a" =~ ^[A-F0-9]+/[A-F0-9]+$ && "$b" =~ ^[A-F0-9]+/[A-F0-9]+$ ]] || die 'Thiếu WAL ghi bền của một bên'
    if [[ "$(sql "$first" -c "SELECT '$a'::pg_lsn >= '$b'::pg_lsn")" == t ]]; then
        printf '%s|%s|%s\n' "$first" "$second" "$a"
    else
        printf '%s|%s|%s\n' "$second" "$first" "$b"
    fi
}

function catch_up() {
    local follower="$1" writer="$2" name
    name="$(application_name "$follower")"
    sql "$follower" -c "ALTER SYSTEM SET primary_conninfo='host=$writer port=5432 user=bzn passfile=/run/bzn-pgpass application_name=$name'" >/dev/null
    sql "$follower" -c 'SELECT pg_reload_conf()' >/dev/null
    wait_sql "$writer" "SELECT count(*) FROM pg_stat_replication
        WHERE application_name='$name' AND state='streaming' AND sync_state='quorum'" 1
}

function stage_failover() {
    local source voter identity timeline
    [[ -s "$primary_file" && ! -e "$pending" ]] || die 'Cần chuẩn bị hai bản sao hoặc xử lý lượt chuyển đang dở'
    source="$(primary)"
    check_node "$source"
    [[ "$(sql "$source" -c "SELECT NOT pg_is_in_recovery() AND current_setting('fsync')='on'
        AND current_setting('synchronous_commit')='on' AND current_setting('synchronous_standby_names')='$sync_names'")" == t ]] || die 'Bản chính chưa ghi đồng bộ'
    identity="$(sql "$source" -c 'SELECT system_identifier FROM pg_control_system()')"
    timeline="$(sql "$source" -c 'SELECT timeline_id FROM pg_control_checkpoint()')"
    [[ "$timeline" =~ ^[0-9]+$ ]] || die 'Thiếu timeline bản chính'
    for voter in "${nodes[@]}"; do
        [[ "$voter" != "$source" ]] || continue
        validate_voter "$voter" "$source" "$identity" "$timeline"
    done

    # Giữ bằng chứng trước khi rào để complete có thể tiếp tục nếu người điều phối dừng giữa chừng.
    write_state "$pending" "$source" "$identity" "$timeline"
}

function fence_with_evidence() {
    local source="$1" identity="$2" timeline="$3" server target follower safe_lsn
    local peers=()
    check_node "$source"
    for server in "${nodes[@]}"; do
        [[ "$server" != "$source" ]] || continue
        check_node "$server"
        if [[ "$(docker inspect -f '{{.State.Running}}' "$source")" == true ]]; then
            validate_voter "$server" "$source" "$identity" "$timeline"
        else
            [[ "$(sql "$server" -c "SELECT pg_is_in_recovery() AND current_setting('fsync')='on'
                   AND NOT pg_is_wal_replay_paused()
                   AND (SELECT system_identifier FROM pg_control_system())='$identity'")" == t ]] \
                || die "Thiếu bản sao đã được xác nhận: $server"
        fi
        peers+=("$server")
    done
    if [[ "$(docker inspect -f '{{.State.Running}}' "$source")" == true ]]; then
        docker kill "$source" >/dev/null
    fi
    if ! fenced "$source"; then
        docker network disconnect --force "$network" "$source"
    fi
    fenced "$source" || die 'Chưa cô lập bản chính cũ'
    IFS='|' read -r target follower safe_lsn < <(choose_target "${peers[@]}")
    write_state "$pending" "$source" "$target" "$follower" "$safe_lsn"
}

function complete_failover() {
    local evidence source target follower safe_lsn
    [[ -s "$pending" ]] || die 'Không tìm thấy lượt chuyển dở'
    mapfile -t evidence < "$pending"
    if [[ "${#evidence[@]}" == 3 ]]; then
        [[ "${evidence[1]}" =~ ^[0-9]+$ && "${evidence[2]}" =~ ^[0-9]+$ ]] || die 'Thiếu định danh hoặc timeline'
        fence_with_evidence "${evidence[@]}"
        mapfile -t evidence < "$pending"
    fi
    [[ "${#evidence[@]}" == 4 ]] || die 'Chưa đủ bằng chứng để nâng bản sao'
    source="${evidence[0]}"
    target="${evidence[1]}"
    follower="${evidence[2]}"
    safe_lsn="${evidence[3]}"
    check_node "$target"
    check_node "$follower"
    fenced "$source" || die 'Bản chính cũ phải tắt và tách mạng'
    [[ "$(sql "$follower" -c 'SELECT pg_is_in_recovery()')" == t ]] || die 'Bản sao còn lại chưa vào recovery'
    [[ "$safe_lsn" =~ ^[A-F0-9]+/[A-F0-9]+$ ]] || die 'LSN không hợp lệ'
    if [[ "$(sql "$target" -c 'SELECT pg_is_in_recovery()')" == t ]]; then
        wait_sql "$target" "SELECT pg_last_wal_replay_lsn() >= '$safe_lsn'::pg_lsn" t
        [[ "$(sql "$target" -c 'SELECT pg_promote(true, 7)')" == t ]] || die 'Chưa nâng được bản sao'
    fi
    catch_up "$follower" "$target"
    write_state "$primary_file" "$target"
    rm "$pending"
    printf '%s|%s|%s\n' "$source" "$target" "$safe_lsn"
}

function rejoin() {
    local source old
    [[ ! -e "$pending" ]] || die 'Còn lượt chuyển đang dở'
    source="$(primary)"
    for old in "${nodes[@]}"; do
        [[ "$old" != "$source" ]] || continue
        if ! docker container inspect "$old" >/dev/null 2>&1; then
            clone_standby "$old" "$source"
        elif fenced "$old"; then
            docker rename "$old" "$old-fenced-$(date +%s%N)"
            clone_standby "$old" "$source"
        fi
        wait_sql "$old" "SELECT count(*) FROM pg_stat_wal_receiver WHERE status='streaming' AND sender_host='$source'" 1
    done
    wait_sql "$source" "SELECT count(*) FROM pg_stat_replication WHERE state='streaming' AND sync_state='quorum'" 2
}

action="${1:-}"
case "$action" in
    primary) primary; exit ;;
    fenced) if fenced "$2"; then printf 'yes\n'; else printf 'no\n'; fi; exit ;;
    hosts)
        if [[ ! -s "$primary_file" ]]; then
            printf '%s:5432\n' "$(ip "$(primary)")"
        else
            for server in "${nodes[@]}"; do
                address="$(ip "$server")"
                if [[ -n "$address" ]]; then
                    printf '%s:5432\n' "$address"
                fi
            done | paste -sd,
        fi
        exit ;;
    status)
        sql "$(primary)" -c 'SELECT application_name, state, sync_state, flush_lsn, replay_lsn FROM pg_stat_replication ORDER BY application_name'
        exit ;;
esac
exec 9>"$state/postgres.lock"
flock -n 9 || die 'Đang có thao tác khác'
case "$action" in
    prepare) [[ ! -e "$pending" ]] || die 'Còn lượt chuyển đang dở'; prepare "$(primary)" ;;
    stage) stage_failover ;;
    failover) stage_failover; complete_failover ;;
    complete) complete_failover ;;
    rejoin) rejoin ;;
    pause-voter|resume-voter)
        [[ ! -e "$pending" || "$action" == resume-voter ]] || die 'Còn lượt chuyển dở'
        check_node "$2"
        [[ "$2" != "$(primary)" ]] || die 'Chỉ tạm dừng bản sao trong diễn tập'
        if [[ "$action" == pause-voter ]]; then docker pause "$2"; else docker unpause "$2"; fi
        ;;
    *) die 'Dùng postgres.sh {prepare|status|stage|failover|complete|rejoin}' ;;
esac
