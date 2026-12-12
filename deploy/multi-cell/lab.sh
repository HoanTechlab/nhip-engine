#!/usr/bin/env bash
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "$0")/../.." && pwd -P)"
cd "$root"
source deploy/cell-local/versions.env
source deploy/multi-cell/versions.env
state="$(realpath -m "$root/local/two-cells")"
vm=deploy/multi-cell/vm.sh
network=bzn-mc-net
pg=deploy/multi-cell/postgres.sh
db="$("$pg" primary)"
bus=bzn-mc-bus
namespace=bzn-cell
leaf_image=bzn/multi-cell-nats:2.15.3
room_bindings='1:manual:1,2:manual:1,3:manual:1,4:bau-cua:4,5:mini-poker:5,6:test-counter:0'

function sql() {
    local database="$1"
    shift
    docker exec -i "$db" psql -X --set=ON_ERROR_STOP=on -U bzn -d "$database" "$@"
}

function start_container() {
    local name="$1"
    shift
    if docker container inspect "$name" >/dev/null 2>&1; then
        [[ "$(docker inspect -f '{{index .Config.Labels "bzn.multi-cell"}}' "$name")" == local ]]
        if [[ "$(docker inspect -f '{{.State.Running}}' "$name")" != true ]]; then
            docker start "$name" >/dev/null
        fi
    else
        docker run -d --name "$name" --label bzn.multi-cell=local --network "$network" "$@" >/dev/null
    fi
}

function secret() {
    if [[ ! -s "$1" ]]; then
        openssl rand -hex 32 > "$1"
    fi
    chmod 600 "$1"
}

function regional() {
    secret "$state/pg-password"
    "$pg" prepare
    db="$("$pg" primary)"
    cat > "$state/nats.conf" <<'EOF'
port: 4222
server_name: regional
jetstream { store_dir: "/data" }
leafnodes { listen: "0.0.0.0:7422" }
EOF
    docker volume create --label bzn.multi-cell=local bzn-mc-js >/dev/null
    start_container "$bus" --mount "type=bind,src=$state/nats.conf,dst=/etc/nats/bzn.conf,readonly" \
        -v bzn-mc-js:/data "$NATS_IMAGE" -c /etc/nats/bzn.conf
    ensure_stream
    # Tín hiệu sức khoẻ thuộc broker vùng. PostgreSQL có thể đổi chủ mà không làm mất đường NATS.
    start_container bzn-mc-region-probe --log-opt max-size=1m --log-opt max-file=2 "$NATS_BOX_IMAGE" \
        nats --server "nats://$bus:4222" reply bzn.regional.health ok --queue regional-health
    for _ in $(seq 1 10); do
        if nats_cli request bzn.regional.health '' >/dev/null 2>&1; then return; fi
        sleep 1
    done
    printf 'Bộ trả lời NATS vùng chưa sẵn sàng.\n' >&2
    return 1
}

function nats_cli() {
    [[ "$(docker inspect -f '{{index .Config.Labels "bzn.multi-cell"}}' "$bus")" == local ]]
    docker run --rm --network "$network" "$NATS_BOX_IMAGE" nats --timeout 4s --server "nats://$bus:4222" "$@"
}

function ensure_stream() {
    if ! nats_cli stream info BALANCE_EVENTS >/dev/null 2>&1; then
        nats_cli stream add BALANCE_EVENTS --subjects 'user.*.out' --storage file --replicas 1 --defaults
    fi
}

function replay_balances() {
    local replay="$1" from="$2" step
    while true; do
        step="$(sql ledger -Atv "job=$replay" -v "cutoff=$from" <<'SQL'
SELECT queued, completed FROM bzn_wallet_replay_balances(:'job'::uuid, :'cutoff'::timestamptz, 500)
SQL
)"
        if [[ "$step" == *'|t' ]]; then
            printf '%s\n' "$step"
            return
        fi
    done
}

function build_apps() {
    ./gradlew :server:services:cell:installDist :server:services:gateway:installDist \
        :server:services:identity:installDist :server:examples:test-games:jar "$@"
    (
        local app stage
        stage="$(mktemp -d "$state/app-build.XXXXXX")"
        trap 'rm -rf -- "$stage"' EXIT
        for app in cell gateway identity; do
            cp -a "server/services/$app/build/install/$app" "$stage/"
        done
        cp server/examples/test-games/build/libs/test-games.jar "$stage/test-games.jar"
        docker build -f deploy/multi-cell/App.Dockerfile --build-arg "JRE_IMAGE=$JRE_IMAGE" \
            -t bzn/multi-cell:dev "$stage"
    )
    local image_id
    image_id="$(docker image inspect -f '{{.Id}}' bzn/multi-cell:dev)"
    app_image="bzn/multi-cell:${image_id#sha256:}"
    docker tag bzn/multi-cell:dev "$app_image"
    docker tag "$NATS_IMAGE" "$leaf_image"
}

function load_images() {
    local cell="$1"
    shift
    docker save "$@" | gzip -1 | "$vm" ssh "$cell" 'gzip -dc | sudo /usr/local/bin/k3s ctr images import -'
}

function migrate() {
    local scope="$1" database="$2" action="$3"
    local -a launcher=(/opt/bzn/cell/bin/cell)
    if [[ "$scope" == ROOM ]]; then
        launcher=(java -cp '/opt/bzn/cell/lib/*:/opt/bzn/examples/test-games.jar' bzn.cell.WalletMain)
    fi
    docker run --rm --network "$network" \
        --mount "type=bind,src=$state/pg-password,dst=/run/pg/password,readonly" \
        -e "BZN_$scope"_DB_URL="jdbc:postgresql://$db:5432/$database" \
        -e "BZN_$scope"_DB_USER=bzn -e "BZN_$scope"_DB_PASSWORD_FILE=/run/pg/password \
        -e "BZN_ROOM_BINDINGS=$room_bindings" "$app_image" "${launcher[@]}" "$action"
}

function configure_identity() {
    secret "$state/otp-key"
    if [[ ! -f "$state/keys.json" ]]; then
        server/services/identity/build/install/identity/bin/identity generate-key "$state/keys.json" multi-cell-local
    fi
    chmod 600 "$state/keys.json"
    python3 - "$state/keys.json" "$state/jwks.json" <<'PY'
import json
import sys
from pathlib import Path

private_keys = json.loads(Path(sys.argv[1]).read_text())["keys"]
public_keys = [{field: key[field] for field in ("kty", "crv", "x", "y", "kid")} for key in private_keys]
Path(sys.argv[2]).write_text(json.dumps({"keys": public_keys}))
PY
}

function kube() {
    local cell="$1"
    shift
    "$vm" kube "$cell" -n "$namespace" "$@"
}

function deploy() {
    local cell="$1"
    kube "$cell" create namespace "$namespace" --dry-run=client -o yaml | kube "$cell" apply -f -
    kube "$cell" create secret generic postgres --from-file="password=$state/pg-password" --dry-run=client -o yaml \
        | kube "$cell" apply -f -
    kube "$cell" create secret generic identity --from-file="$state/otp-key" --from-file="$state/keys.json" \
        --dry-run=client -o yaml | kube "$cell" apply -f -
    kube "$cell" create configmap gateway-jwks --from-file="$state/jwks.json" --dry-run=client -o yaml \
        | kube "$cell" apply -f -
    local broker db_hosts leaf_hash settings_hash
    broker="$(container_ip "$bus")"
    db_hosts="$("$pg" hosts)"
    leaf_hash="$(printf '%s\n' "$cell" "$broker" | sha256sum | cut -d' ' -f1)"
    settings_hash="$( { printf '%s\n' "$cell" "$broker" "$db_hosts" "$room_bindings"; sed '/^---$/q' deploy/multi-cell/services.yaml; } \
        | sha256sum | cut -d' ' -f1)"
    sed -e "s|__CELL__|$cell|g" -e "s|__APP_IMAGE__|$app_image|g" -e "s|__NATS_IMAGE__|$leaf_image|g" \
        -e "s|__BUS_IP__|$broker|g" -e "s|__DB_HOSTS__|$db_hosts|g" \
        -e "s|__ROOM_BINDINGS__|$room_bindings|g" \
        -e "s|__LEAF_HASH__|$leaf_hash|g" -e "s|__SETTINGS_HASH__|$settings_hash|g" \
        deploy/multi-cell/services.yaml | kube "$cell" apply -f -
}

function container_ip() {
    docker inspect -f '{{(index .NetworkSettings.Networks "bzn-mc-net").IPAddress}}' "$1"
}

function leaf_link() {
    local cell="$1" mode="$2" broker
    local nft=/var/lib/rancher/k3s/data/current/bin/aux/nft
    broker="$(container_ip "$bus")"
    [[ "$broker" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]]
    if "$vm" ssh "$cell" "sudo $nft list table inet bzn_lab_leaf" >/dev/null 2>&1; then
        "$vm" ssh "$cell" "sudo $nft delete table inet bzn_lab_leaf"
    fi
    if [[ "$mode" == off ]]; then
        "$vm" ssh "$cell" "sudo $nft -f -" <<EOF
table inet bzn_lab_leaf {
  chain forward {
    type filter hook forward priority -10;
    ip daddr $broker tcp dport 7422 counter drop
  }
}
EOF
    fi
}

function gateway_metrics() {
    kube "$1" exec "$2" --request-timeout=4s -- bash -ec '
        exec 3<>/dev/tcp/127.0.0.1/18082
        printf "GET /metrics HTTP/1.0\r\n\r\n" >&3
        IFS= read -r status <&3
        [[ "$status" == "HTTP/1.1 200 "* ]]
        while IFS= read -r line <&3 && [[ "$line" != $'\''\r'\'' ]]; do :; done
        cat <&3'
}

function metrics() {
    local cell pod pods
    for cell in a b; do
        pods="$(kube "$cell" get pods -l app=gateway --field-selector=status.phase=Running --request-timeout=5s -o name)"
        [[ -n "$pods" ]] || { printf 'Ô %s chưa có gateway chạy.\n' "$cell" >&2; return 1; }
        while IFS= read -r pod; do
            [[ -n "$pod" ]] || continue
            printf 'cell=%s gateway=%s\n' "$cell" "$pod"
            gateway_metrics "$cell" "$pod"
        done <<<"$pods"
    done
    sql journal -Atc "SELECT 'live_room_nodes|' || cell || '|' || count(*) FROM node_lease
        WHERE expires_at > clock_timestamp() GROUP BY cell ORDER BY cell"
    sql journal -Atc "SELECT 'rooms_at_live_owner|' || p.active_cell || '|' || count(*)
        FROM room_placement p JOIN room_head h USING (room_id) JOIN node_lease l ON l.node_id=h.owner_node
        WHERE l.expires_at > clock_timestamp() AND l.cell=p.active_cell GROUP BY p.active_cell ORDER BY p.active_cell"
    sql ledger -Atc "SELECT 'outbox_pending|' || count(*) FROM outbox WHERE published_at IS NULL"
    sql ledger -Atc "SELECT 'oldest_pending_hold_seconds|' || coalesce(ceil(max(extract(epoch FROM
        (clock_timestamp() - uuid_extract_timestamp(tx_id))))),0) FROM tx_registry WHERE state=1"
    "$pg" status
    deploy/multi-cell/dr.sh status
}

function ready() {
    local cell="$1"
    kube "$cell" rollout status deployment/nats --timeout=60s
    kube "$cell" rollout status deployment/gateway --timeout=60s
    kube "$cell" rollout status deployment/identity --timeout=60s
    kube "$cell" rollout status deployment/room --timeout=60s
    kube "$cell" rollout status deployment/wallet --timeout=60s
    # Sau khi VM khởi động lại, kiểm tra tiến trình thật trước khi mở port-forward.
    for _ in $(seq 1 40); do
        if kube "$cell" --request-timeout=3s exec deployment/gateway -- bash -ec ': </dev/tcp/127.0.0.1/18082' >/dev/null 2>&1 \
           && kube "$cell" --request-timeout=3s exec deployment/identity -- bash -ec ': </dev/tcp/127.0.0.1/18081' >/dev/null 2>&1; then
            return
        fi
        sleep 1
    done
    printf 'Gateway hoặc Identity ở ô %s chưa lắng nghe.\n' "$cell" >&2
    return 1
}

action="${1:-}"
if (( $# )); then shift; fi
case "$action" in
    up)
        "$vm" tools
        regional
        build_apps "$@"
        configure_identity
        migrate WALLET ledger migrate
        migrate ROOM journal room-migrate
        sql ledger <<'SQL'
SELECT bzn_wallet_open_aggregate(2, game, currency, true)
  FROM unnest(ARRAY[4,5]) game CROSS JOIN unnest(ARRAY[1,2]) currency;
SELECT bzn_wallet_open_aggregate(3, 5, currency, false) FROM unnest(ARRAY[1,2]) currency;
SQL
        sql journal <<'SQL'
BEGIN;
SELECT bzn_place_room(2, 'regional-round', 'a', 'b') WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=2);
SELECT bzn_place_room(3, 'regional-round', 'b', 'a') WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=3);
SELECT bzn_place_room(4, 'regional-round', 'a', 'b') WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=4);
SELECT bzn_place_room(5, 'regional-round', 'b', 'a') WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=5);
SELECT bzn_place_room(6, 'regional-state', 'a', 'b') WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=6);
COMMIT;
SQL
        for cell in a b; do
            "$vm" start "$cell"
            load_images "$cell" "$app_image" "$leaf_image"
            deploy "$cell"
        done
        ready a
        ready b
        sql journal -Atc "SELECT bzn_place_room(1, 'regional-round', 'a', 'b')
            WHERE NOT EXISTS (SELECT 1 FROM room_placement WHERE room_id=1)"
        ;;
    kube) kube "$@" ;;
    load-image) load_images "$@" ;;
    sql) sql "$@" ;;
    postgres) "$pg" "$@" ;;
    dr) deploy/multi-cell/dr.sh "$@" ;;
    move-room)
        result="$(sql journal -Atv "room=$1" -v "epoch=$2" -v "target=$3" -v "standby=$4" <<'SQL'
SELECT bzn_move_room(:'room'::bigint, :'epoch'::bigint, :'target', :'standby')
SQL
)"
        [[ -n "$result" ]] || { printf 'Phân công phòng đã đổi hoặc ô đích chưa sẵn sàng.\n' >&2; exit 1; }
        printf '%s\n' "$result"
        ;;
    leaf-off) leaf_link "$1" off ;;
    leaf-on) leaf_link "$1" on ;;
    stream-info) nats_cli stream info BALANCE_EVENTS --json ;;
    stream-get) nats_cli stream get BALANCE_EVENTS "$1" --json ;;
    stream-reset)
        nats_cli stream rm BALANCE_EVENTS --force >/dev/null
        ensure_stream
        ;;
    replay-balances) replay_balances "$@" ;;
    start)
        "$vm" start "$1"
        ready "$1"
        ;;
    kill) "$vm" kill "$1" ;;
    gateway-metrics) gateway_metrics "$@" ;;
    metrics) metrics ;;
    status)
        for cell in a b; do
            kube "$cell" get pods
        done
        sql ledger -Atc 'SELECT owner_node, count(*) FROM partition_head GROUP BY owner_node ORDER BY owner_node'
        sql journal -Atc 'SELECT room_id, owner_node, owner_epoch, last_seq FROM room_head ORDER BY room_id'
        ;;
    *) printf 'Dùng lab.sh {up [tham số Gradle]|status|kube a ...|kube b ...}\n' >&2; exit 2 ;;
esac
