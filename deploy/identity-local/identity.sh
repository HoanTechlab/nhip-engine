#!/usr/bin/env bash
# Dịch vụ Identity với OTP thử, chỉ phục vụ loopback.
set -euo pipefail
umask 077

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)"
export BZN_ID_LOCAL_STATE="${BZN_ID_LOCAL_STATE:-${XDG_STATE_HOME:-$HOME/.local/state}/bitzero-next/identity}"
export BZN_ID_LOCAL_DB_PORT="${BZN_ID_LOCAL_DB_PORT:-15436}"
port="${BZN_ID_LOCAL_PORT:-18081}"
unit=bzn-p1-identity
compose=(docker compose -f "$root/deploy/identity-local/compose.yaml")
app="$root/server/services/identity/build/install/identity/bin/identity"
health="http://127.0.0.1:$port/identity/health"

port_free() {
    if [[ -n "$(ss -H -ltn "sport = :$1")" ]]; then
        printf 'Port %s đang có tiến trình lắng nghe.\n' "$1" >&2
        return 1
    fi
}

status() {
    systemctl --user is-active "$unit.service"
    curl -fs --retry 8 --retry-delay 1 --retry-connrefused "$health"
    printf '\n'
    ss -ltnp "( sport = :$port or sport = :$BZN_ID_LOCAL_DB_PORT )"
}

case "${1:-}" in
    up)
        if systemctl --user is-active --quiet "$unit.service"; then
            status
            exit
        fi
        port_free "$port"
        db_id="$("${compose[@]}" ps -q db)"
        if [[ -z "$db_id" ]]; then
            port_free "$BZN_ID_LOCAL_DB_PORT"
        elif [[ "$(docker port "$db_id" 5432/tcp)" != "127.0.0.1:$BZN_ID_LOCAL_DB_PORT" ]]; then
            printf 'PostgreSQL Identity đang dùng cấu hình port khác.\n' >&2
            exit 1
        fi
        cd "$root"
        ./gradlew :server:services:identity:installDist
        install -d -m 700 "$BZN_ID_LOCAL_STATE" "$BZN_ID_LOCAL_STATE/inbox"
        for item in pg-password otp-key; do
            if [[ ! -e "$BZN_ID_LOCAL_STATE/$item" ]]; then
                secret="$(mktemp "$BZN_ID_LOCAL_STATE/.secret.XXXXXXXX")"
                openssl rand -hex 32 > "$secret"
                mv -- "$secret" "$BZN_ID_LOCAL_STATE/$item"
            fi
            chmod 600 "$BZN_ID_LOCAL_STATE/$item"
        done
        if [[ ! -e "$BZN_ID_LOCAL_STATE/keys.json" ]]; then
            "$app" generate-key "$BZN_ID_LOCAL_STATE/keys.json" p1-local-1
        fi
        "${compose[@]}" up -d --wait db
        if systemctl --user is-failed --quiet "$unit.service"; then
            systemctl --user reset-failed "$unit.service"
        fi
        systemd-run --user --unit="$unit" --working-directory="$root" --property=Restart=on-failure \
            --setenv="JAVA_HOME=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")}" \
            --setenv="BZN_ID_DB_URL=jdbc:postgresql://127.0.0.1:$BZN_ID_LOCAL_DB_PORT/identity" \
            --setenv="BZN_ID_STANDALONE=true" \
            --setenv="BZN_ID_DB_USER=identity" \
            --setenv="BZN_ID_PORT=$port" \
            --setenv="BZN_ID_ORIGIN=http://127.0.0.1:$port" \
            --setenv="BZN_ID_LOCAL_HTTP_COOKIE=true" \
            --setenv="BZN_ID_ACTIVE_KID=p1-local-1" \
            --setenv="BZN_ID_DB_PASSWORD_FILE=$BZN_ID_LOCAL_STATE/pg-password" \
            --setenv="BZN_ID_OTP_KEY_FILE=$BZN_ID_LOCAL_STATE/otp-key" \
            --setenv="BZN_ID_KEYS_FILE=$BZN_ID_LOCAL_STATE/keys.json" \
            --setenv="BZN_ID_OTP_INBOX=$BZN_ID_LOCAL_STATE/inbox" \
            "$app"
        status
        ;;
    status) status ;;
    down)
        if systemctl --user is-active --quiet "$unit.service"; then
            systemctl --user stop "$unit.service"
        fi
        "${compose[@]}" stop db
        ;;
    *)
        printf 'Dùng %s {up|status|down}\n' "${0##*/}" >&2
        exit 2
        ;;
esac
