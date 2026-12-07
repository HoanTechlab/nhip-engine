#!/bin/bash
# Ô thử cục bộ cho S5 (kế hoạch bản 2.1 mục 5.7, 8): kind với Kubernetes 1.36, 1 control-plane + 3 worker gán 3 zone,
# CloudNativePG 1.30 + PostgreSQL 18.7 (3 bản, Q1 mặc định), NATS JetStream R3.
#
#   ./cell.sh tools            tải kind, kubectl (kiểm SHA-256) và manifest CloudNativePG (kiểm SHA-256)
#   ./cell.sh up               dựng ô (mặc định từ chối nếu RAM trống < BZN_CELL_MIN_MEM_MB, mặc định 3500)
#   ./cell.sh mode q1|q2       đổi chế độ đồng bộ: q1 = ANY 1 + failover quorum, q2 = ANY 2
#   ./cell.sh status | down
#   ./cell.sh kubectl ...      kubectl với kubeconfig của ô
#   ./cell.sh psql [sql]       psql trên bản chính (superuser trong pod)
#   ./cell.sh zone-node <zone> tên container docker của node thuộc zone (để diễn tập mất zone)
#   ./cell.sh drill-image      dựng image CellDrill, nạp vào node control-plane (không đẩy registry)
#   ./cell.sh drill <tên> <setup|run> [--k v ...]   chạy CellDrill thành Job trên node control-plane, in kết quả
#                              (DRILL_DETACH=1: tạo Job rồi trả về; `./cell.sh drill-wait <tên>` để lấy kết quả)
#
# BZN_CELL_CLUSTER chọn cụm kind. Mỗi cụm có kubeconfig riêng trong local/. API chỉ nghe 127.0.0.1, cổng ngẫu nhiên.
# Không mở NodePort/port host nào khác. BZN_CELL_DB chọn tên cụm PostgreSQL (mặc định wallet-db).
# BZN_DRILL_DATABASE chọn database của Job trong cụm PostgreSQL đã chọn (mặc định bzn).
# BZN_DRILL_TAG chọn ảnh bzn/cell-drill riêng cho lượt so sánh.
# BZN_DRILL_JAVA_OPTS đặt tuỳ chọn JVM riêng cho Job, ví dụ giới hạn số bộ xử lý Java thấy.
set -euo pipefail
D=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$D/../.." && pwd)
# shellcheck source=versions.env
source "$D/versions.env"
CLUSTER=${BZN_CELL_CLUSTER:-bzn-cell}
[[ "$CLUSTER" =~ ^[a-z][a-z0-9-]{0,23}[a-z0-9]$ ]] || { echo "BZN_CELL_CLUSTER: cần tên dài 2–25 ký tự" >&2; exit 2; }
STATE="$ROOT/local/cell"
DRILL_TAG=${BZN_DRILL_TAG:-dev}
if [ "$CLUSTER" != bzn-cell ]; then
  STATE="$ROOT/local/cell-$CLUSTER"
  DRILL_TAG=${BZN_DRILL_TAG:-$CLUSTER}
fi
[[ "$DRILL_TAG" =~ ^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$ ]] || { echo "BZN_DRILL_TAG không hợp lệ" >&2; exit 2; }
DRILL_IMAGE="bzn/cell-drill:$DRILL_TAG"
TOOLS="${BZN_TOOLS_BIN:-$ROOT/local/tools/bin}"
KIND="$TOOLS/kind"
KUBECTL="$TOOLS/kubectl"
CNPG_MANIFEST="$STATE/cnpg-$CNPG_VERSION.yaml"
export KUBECONFIG="$STATE/kubeconfig"
NS=bzn
DB=${BZN_CELL_DB:-wallet-db}
[[ "$DB" =~ ^[a-z][a-z0-9-]{0,23}[a-z0-9]$ ]] || { echo "BZN_CELL_DB: cần tên Kubernetes dài 2–25 ký tự" >&2; exit 2; }

log() { echo "[cell] $*" >&2; }
die() { echo "[cell] LỖI: $*" >&2; exit 1; }
k() { "$KUBECTL" --context "kind-$CLUSTER" "$@"; }

fetch_verified() { # url sha256 dest
  local url=$1 sum=$2 dest=$3 tmp
  if [ -f "$dest" ] && echo "$sum  $dest" | sha256sum -c --status -; then return; fi
  tmp=$(mktemp "$dest.XXXX")
  curl -fsSL -o "$tmp" "$url"
  echo "$sum  $tmp" | sha256sum -c --status - || { rm -f "$tmp"; die "SHA-256 không khớp: $url"; }
  mv "$tmp" "$dest"
}

cmd_tools() {
  mkdir -p "$TOOLS" "$STATE"
  fetch_verified "https://github.com/kubernetes-sigs/kind/releases/download/$KIND_VERSION/kind-linux-amd64" \
    "$KIND_SHA256" "$TOOLS/kind"
  fetch_verified "https://dl.k8s.io/release/$KUBECTL_VERSION/bin/linux/amd64/kubectl" "$KUBECTL_SHA256" "$TOOLS/kubectl"
  chmod 0755 "$TOOLS/kind" "$TOOLS/kubectl"
  fetch_verified "https://github.com/cloudnative-pg/cloudnative-pg/releases/download/v$CNPG_VERSION/cnpg-$CNPG_VERSION.yaml" \
    "$CNPG_MANIFEST_SHA256" "$CNPG_MANIFEST"
  "$KIND" version >&2
  "$KUBECTL" version --client >&2
}

exists() { "$KIND" get clusters 2>/dev/null | grep -qx "$CLUSTER"; }

preflight() {
  command -v docker >/dev/null || die "cần docker"
  [ -x "$KIND" ] && [ -x "$KUBECTL" ] && [ -f "$CNPG_MANIFEST" ] || die "chạy '$0 tools' trước (hoặc đặt BZN_TOOLS_BIN)"
  local avail_mb min_mb=${BZN_CELL_MIN_MEM_MB:-3500}
  avail_mb=$(awk '/MemAvailable/{print int($2/1024)}' /proc/meminfo)
  [ "$avail_mb" -ge "$min_mb" ] || die "RAM trống ${avail_mb} MB < ${min_mb} MB; máy dùng chung, không dựng ô (đặt BZN_CELL_MIN_MEM_MB để đổi ngưỡng)"
  log "RAM trống ${avail_mb} MB"
}

render() { sed -e "s|__PG_IMAGE__|$PG_IMAGE|g" -e "s|__NATS_IMAGE__|$NATS_IMAGE|g" "$1"; }

apply_wallet() {
  local spec result attempt
  spec=$(render "$D/manifests/wallet-db.yaml" | sed "s/^  name: wallet-db$/  name: $DB/")
  for attempt in $(seq 1 15); do
    if result=$(k --request-timeout=15s apply -f - <<<"$spec" 2>&1); then
      printf '%s\n' "$result"
      return
    fi
    # Lần dựng đầu, Service có thể chưa chuyển tiếp tới webhook dù Deployment đã Ready.
    case "$result" in
      *'failed calling webhook'*)
        case "$result" in
          *'connection refused'*|*'no endpoints available'*|*'context deadline exceeded'*) ;;
          *) die "$result" ;;
        esac ;;
      *) die "$result" ;;
    esac
    [ "$attempt" -ne 1 ] || log "đợi webhook CloudNativePG sẵn sàng"
    sleep 2
  done
  die "$result"
}

cmd_up() {
  preflight
  mkdir -p "$STATE"
  if exists; then
    log "cụm $CLUSTER đã có"
  else
    "$KIND" create cluster --name "$CLUSTER" --config "$D/kind.yaml" --image "$KIND_NODE_IMAGE" \
      --kubeconfig "$KUBECONFIG" --wait 180s
  fi
  local bind
  bind=$(docker port "$CLUSTER-control-plane" 6443/tcp)
  case "$bind" in 127.0.0.1:*) log "API server: $bind" ;; *) die "API server không chỉ nghe loopback: $bind" ;; esac

  log "CloudNativePG $CNPG_VERSION"
  k apply --server-side --force-conflicts -f "$CNPG_MANIFEST" >/dev/null
  k -n cnpg-system patch deployment cnpg-controller-manager --type merge --patch-file "$D/manifests/operator-placement.yaml" >/dev/null
  k -n cnpg-system rollout status deployment/cnpg-controller-manager --timeout=300s

  k get namespace "$NS" >/dev/null 2>&1 || k create namespace "$NS"
  apply_wallet
  render "$D/manifests/nats.yaml" | k apply -f -
  log "chờ DB ví (3 bản)"
  k -n "$NS" wait "cluster/$DB" --for=condition=Ready --timeout=900s
  log "chờ NATS"
  k -n "$NS" rollout status statefulset/nats --timeout=600s
  cmd_status
}

cmd_mode() {
  local n
  case "${1:-}" in q1) n=1 ;; q2) n=2 ;; *) die "usage: $0 mode q1|q2" ;; esac
  k -n "$NS" patch cluster "$DB" --type merge -p "{\"spec\":{\"postgresql\":{\"synchronous\":{\"number\":$n}}}}"
  log "đợi synchronous_standby_names đổi"
  local want="ANY $n" i
  for i in $(seq 1 60); do
    if cmd_psql "SHOW synchronous_standby_names" 2>/dev/null | grep -q "^$want "; then
      cmd_psql "SHOW synchronous_standby_names"
      return
    fi
    sleep 2
  done
  die "synchronous_standby_names chưa thành '$want ...'"
}

primary_pod() { k -n "$NS" get cluster "$DB" -o jsonpath='{.status.currentPrimary}'; }

cmd_psql() {
  local pod
  pod=$(primary_pod)
  if [ $# -gt 0 ]; then
    k -n "$NS" exec "$pod" -c postgres -- psql -U postgres -d bzn -XAtc "$*"
  else
    k -n "$NS" exec -it "$pod" -c postgres -- psql -U postgres -d bzn
  fi
}

cmd_status() {
  k get nodes -L topology.kubernetes.io/zone
  k -n "$NS" get pods -o wide
  k -n "$NS" get cluster "$DB" -o jsonpath='{"primary: "}{.status.currentPrimary}{"\nphase: "}{.status.phase}{"\n"}'
}

cmd_zone_node() {
  local zone=${1:?zone} node
  node=$(k get nodes -l "topology.kubernetes.io/zone=$zone" -o jsonpath='{.items[0].metadata.name}')
  [ -n "$node" ] || die "không có node ở $zone"
  echo "$node"
}

cmd_drill_image() {
  (cd "$ROOT" && ./gradlew -q :server:services:wallet:drillDist)
  local ctx
  ctx=$(mktemp -d)
  cp -r "$ROOT/server/services/wallet/build/drill/lib" "$ctx/lib"
  docker build -q --build-arg "JRE_IMAGE=$JRE_IMAGE" -t "$DRILL_IMAGE" -f "$D/drill/Dockerfile" "$ctx" >/dev/null
  rm -rf "$ctx"
  "$KIND" load docker-image "$DRILL_IMAGE" --name "$CLUSTER" --nodes "$CLUSTER-control-plane"
}

# Job chạy trên node control-plane (không bị diễn tập "mất zone" làm chết), đọc URL JDBC từ secret của CloudNativePG cho DB đã chọn.
cmd_drill() {
  local name=${1:?tên job} args="" a database=${BZN_DRILL_DATABASE:-bzn}
  local jvm_env="" jvm_value
  [[ "$database" =~ ^[a-z][a-z0-9_]{0,62}$ ]] || die "BZN_DRILL_DATABASE không hợp lệ"
  if [ -n "${BZN_DRILL_JAVA_OPTS:-}" ]; then
    jvm_value=$(python3 -c 'import json, sys; print(json.dumps(sys.argv[1]))' "$BZN_DRILL_JAVA_OPTS")
    jvm_env=$'            - name: JAVA_TOOL_OPTIONS\n              value: '"$jvm_value"
  fi
  shift
  for a in "$@"; do args+="\"$a\", "; done
  k -n "$NS" delete job "$name" --ignore-not-found >/dev/null
  k apply -f - >/dev/null <<YAML
apiVersion: batch/v1
kind: Job
metadata:
  name: $name
  namespace: $NS
spec:
  backoffLimit: 0
  ttlSecondsAfterFinished: 86400
  template:
    metadata:
      labels:
        app: cell-drill
    spec:
      restartPolicy: Never
      nodeSelector:
        node-role.kubernetes.io/control-plane: ""
      tolerations:
        - key: node-role.kubernetes.io/control-plane
          operator: Exists
          effect: NoSchedule
      containers:
        - name: drill
          image: $DRILL_IMAGE
          imagePullPolicy: Never
          args: [${args%, }]
          env:
$jvm_env
            - name: BZN_JDBC_DATABASE
              value: "$database"
            - name: BZN_JDBC_URL
              valueFrom:
                secretKeyRef:
                  name: ${DB}-app
                  key: jdbc-uri
          resources:
            requests:
              cpu: 500m
              memory: 512Mi
            limits:
              memory: 1Gi
YAML
  [ "${DRILL_DETACH:-0}" = 1 ] && return
  cmd_drill_wait "$name"
}

# Không dùng `logs -f`: kubelet trong node kind theo dõi log bằng inotify, mà giới hạn inotify của máy dev thấp.
cmd_drill_wait() {
  local name=${1:?tên job} end=$((SECONDS + ${BZN_DRILL_TIMEOUT:-1800})) st
  while :; do
    st=$(k -n "$NS" get job "$name" -o jsonpath='{.status.succeeded}/{.status.failed}')
    case "$st" in 1/*) break ;; */1) k -n "$NS" logs "job/$name" | tail -50 >&2; die "job $name thất bại" ;; esac
    [ "$SECONDS" -lt "$end" ] || die "job $name quá giờ"
    sleep 2
  done
  k -n "$NS" logs "job/$name"
}

case "${1:-}" in
  tools) cmd_tools ;;
  drill-image) cmd_drill_image ;;
  drill) shift; cmd_drill "$@" ;;
  drill-wait) shift; cmd_drill_wait "$@" ;;
  up) cmd_up ;;
  down) if exists; then "$KIND" delete cluster --name "$CLUSTER" --kubeconfig "$KUBECONFIG"; fi ;;
  mode) shift; cmd_mode "$@" ;;
  status) cmd_status ;;
  kubectl) shift; exec "$KUBECTL" --context "kind-$CLUSTER" "$@" ;;
  psql) shift; cmd_psql "$@" ;;
  zone-node) shift; cmd_zone_node "$@" ;;
  *) sed -n '2,18p' "$0" >&2; exit 2 ;;
esac
