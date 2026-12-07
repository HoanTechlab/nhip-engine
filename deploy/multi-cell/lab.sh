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
db=bzn-mc-db
bus=bzn-mc-bus
namespace=bzn-cell
leaf_image=bzn/multi-cell-nats:2.15.3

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
    docker volume create --label bzn.multi-cell=local bzn-mc-pg >/dev/null
    start_container "$db" -e POSTGRES_USER=bzn -e POSTGRES_DB=ledger -e POSTGRES_PASSWORD_FILE=/run/bzn-password \
        --mount "type=bind,src=$state/pg-password,dst=/run/bzn-password,readonly" \
        -v bzn-mc-pg:/var/lib/postgresql "$POSTGRES_IMAGE"

    for _ in $(seq 1 30); do
        if docker exec "$db" pg_isready -h 127.0.0.1 -q -U bzn -d ledger; then
            break
        fi
        sleep 1
    done
    local database
    for database in journal identity; do
        if [[ "$(sql ledger -Atc "SELECT count(*) FROM pg_database WHERE datname='$database'")" == 0 ]]; then
            docker exec "$db" createdb -U bzn "$database"
        fi
    done
    cat > "$state/nats.conf" <<'EOF'
port: 4222
server_name: regional
jetstream { store_dir: "/data" }
leafnodes { listen: "0.0.0.0:7422" }
EOF
    docker volume create --label bzn.multi-cell=local bzn-mc-js >/dev/null
    start_container "$bus" --mount "type=bind,src=$state/nats.conf,dst=/etc/nats/bzn.conf,readonly" \
        -v bzn-mc-js:/data "$NATS_IMAGE" -c /etc/nats/bzn.conf
    local nats=(docker run --rm --network "$network" "$NATS_BOX_IMAGE" nats --timeout 4s --server "nats://$bus:4222")
    if ! "${nats[@]}" stream info BALANCE_EVENTS >/dev/null 2>&1; then
        "${nats[@]}" stream add BALANCE_EVENTS --subjects 'user.*.out' --storage file --replicas 1 --defaults
    fi
}

function build_apps() {
    ./gradlew :server:services:cell:installDist :server:services:gateway:installDist \
        :server:services:identity:installDist "$@"
    mkdir -p "$state/app"
    local app
    for app in cell gateway identity; do
        cp -a "server/services/$app/build/install/$app" "$state/app/"
    done
    docker build -f deploy/multi-cell/App.Dockerfile --build-arg "JRE_IMAGE=$JRE_IMAGE" \
        -t bzn/multi-cell:dev "$state/app"
    local image_id
    image_id="$(docker image inspect -f '{{.Id}}' bzn/multi-cell:dev)"
    app_image="bzn/multi-cell:${image_id#sha256:}"
    docker tag bzn/multi-cell:dev "$app_image"
    docker tag "$NATS_IMAGE" "$leaf_image"
}

function load_images() {
    local cell="$1"
    docker save "$app_image" "$leaf_image" | gzip -1 | "$vm" ssh "$cell" 'gzip -dc | sudo /usr/local/bin/k3s ctr images import -'
}

function migrate() {
    local scope="$1" database="$2" action="$3"
    docker run --rm --network "$network" \
        --mount "type=bind,src=$state/pg-password,dst=/run/pg/password,readonly" \
        -e "BZN_$scope"_DB_URL="jdbc:postgresql://$db:5432/$database" \
        -e "BZN_$scope"_DB_USER=bzn -e "BZN_$scope"_DB_PASSWORD_FILE=/run/pg/password \
        -e BZN_ROOM_IDS=1 "$app_image" /opt/bzn/cell/bin/cell "$action"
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
    sed -e "s|__CELL__|$cell|g" -e "s|__APP_IMAGE__|$app_image|g" -e "s|__NATS_IMAGE__|$leaf_image|g" \
        -e "s|__BUS_IP__|$(container_ip "$bus")|g" -e "s|__DB_IP__|$(container_ip "$db")|g" \
        deploy/multi-cell/services.yaml | kube "$cell" apply -f -
}

function container_ip() {
    docker inspect -f '{{(index .NetworkSettings.Networks "bzn-mc-net").IPAddress}}' "$1"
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
        for cell in a b; do
            "$vm" start "$cell"
            load_images "$cell"
            deploy "$cell"
        done
        ready a
        ready b
        ;;
    kube) kube "$@" ;;
    sql) sql "$@" ;;
    start)
        "$vm" start "$1"
        ready "$1"
        ;;
    kill) "$vm" kill "$1" ;;
    status)
        for cell in a b; do
            kube "$cell" get pods
        done
        sql ledger -Atc 'SELECT owner_node, count(*) FROM partition_head GROUP BY owner_node ORDER BY owner_node'
        sql journal -Atc 'SELECT room_id, owner_node, owner_epoch, last_seq FROM room_head ORDER BY room_id'
        ;;
    *) printf 'Dùng lab.sh {up [tham số Gradle]|status|kube a ...|kube b ...}\n' >&2; exit 2 ;;
esac
