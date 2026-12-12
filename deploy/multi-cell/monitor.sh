#!/usr/bin/env bash
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "$0")/../.." && pwd -P)"
cd "$root"
source_dir="$root/deploy/multi-cell/monitor"
export BZN_MONITOR_STATE="$(realpath -m "$root/local/two-cells/monitoring")"
export BZN_MONITOR_PROMETHEUS_PORT="${BZN_MONITOR_PROMETHEUS_PORT:-46444}"
export BZN_MONITOR_GRAFANA_PORT="${BZN_MONITOR_GRAFANA_PORT:-46445}"
unit=bzn-mc-monitoring-collector.service
description='bitzero-next multi-cell metrics collector'

function fail() { printf 'Giám sát lab: %s\n' "$*" >&2; exit 1; }

function compose() {
    docker compose --project-name bzn-mc-monitoring -f "$source_dir/compose.yaml" "$@"
}

function prepare_config() {
    local file target
    install -d -m 0755 "$BZN_MONITOR_STATE/samples" "$BZN_MONITOR_STATE/config"
    while IFS= read -r file; do
        target="$BZN_MONITOR_STATE/config/${file#"$source_dir/"}"
        install -d -m 0755 "$(dirname -- "$target")"
        install -m 0644 "$file" "$target"
    done < <(find "$source_dir/prometheus" "$source_dir/grafana" -type f)
    find "$BZN_MONITOR_STATE/config" -type d -exec chmod 0755 {} +
}

function check_port() {
    local service="$1" inside="$2" port="$3"
    [[ "$port" =~ ^[1-9][0-9]{0,4}$ ]] && (( port > 1023 && port <= 65535 )) || fail "Port không hợp lệ: $port"
    if [[ -n "$(ss -Hltn "sport = :$port")" ]]; then
        [[ "$(compose port "$service" "$inside" 2>/dev/null)" == "127.0.0.1:$port" ]] \
            || fail "Port $port đã có dịch vụ sử dụng"
    fi
}

function stop_collector() {
    local load
    load="$(systemctl --user show -p LoadState --value "$unit")"
    if [[ "$load" == not-found ]]; then return; fi
    [[ "$(systemctl --user show -p Description --value "$unit")" == "$description" ]] \
        || fail 'Tiến trình lấy số đo trùng tên với dịch vụ khác'
    systemctl --user stop "$unit"
}

function check_config() {
    compose run --rm --no-deps --entrypoint /bin/promtool prometheus check config /etc/bzn/prometheus.yaml
}

case "${1:-}" in
    up)
        [[ "$BZN_MONITOR_PROMETHEUS_PORT" != "$BZN_MONITOR_GRAFANA_PORT" ]] || fail 'Hai dịch vụ cần hai port riêng'
        check_port prometheus 9090 "$BZN_MONITOR_PROMETHEUS_PORT"
        check_port grafana 3000 "$BZN_MONITOR_GRAFANA_PORT"
        prepare_config
        check_config
        compose up -d
        stop_collector
        systemd-run --user --quiet --collect --unit "$unit" --description "$description" \
            --property=Restart=on-failure --property=RestartSec=5s \
            python3 "$source_dir/collect.py" "$BZN_MONITOR_STATE/samples/bzn.prom"
        for _ in $(seq 1 90); do
            if curl --silent --fail --max-time 1 "http://127.0.0.1:$BZN_MONITOR_PROMETHEUS_PORT/-/ready" >/dev/null \
                && curl --silent --fail --max-time 1 "http://127.0.0.1:$BZN_MONITOR_GRAFANA_PORT/api/health" >/dev/null; then
                compose kill -s SIGHUP prometheus
                compose ps
                exit 0
            fi
            sleep 1
        done
        fail 'Grafana hoặc Prometheus chưa sẵn sàng'
        ;;
    test)
        prepare_config
        check_config
        compose run --rm --no-deps --entrypoint /bin/promtool prometheus test rules /etc/bzn/alerts.test.yaml
        ;;
    status)
        compose ps
        systemctl --user status --no-pager "$unit"
        ;;
    down)
        stop_collector
        compose down
        ;;
    *) fail 'Dùng monitor.sh {up|test|status|down}' ;;
esac
