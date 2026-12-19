#!/usr/bin/env bash
set -euo pipefail
umask 077
state="${XDG_STATE_HOME:-$HOME/.local/state}/bzn-games"
export JAVA_HOME="$(cat java-home)"
export PATH="$JAVA_HOME/bin:$PATH"
export JAVA_TOOL_OPTIONS='-Xms32m -Xmx384m -XX:ActiveProcessorCount=2 -XX:+ExitOnOutOfMemoryError'
export BZN_ID_ORIGIN="https://$(cat hostname)"
case "${1:?}" in
 identity)
    export BZN_ID_DB_URL=jdbc:postgresql://127.0.0.1:3090/guests BZN_ID_DB_USER=guests
    export BZN_ID_DB_PASSWORD_FILE="$state/guests" BZN_ID_PORT=3088 BZN_ID_STANDALONE=true BZN_ID_ALLOW_GUESTS=true
    export BZN_ID_PASSWORD_LOGIN=true
    export BZN_ID_NOTIFY_NATS_URLS="nats://$(cat "$state/token")@127.0.0.1:3091"
    if [[ -r "$state/push.json" && -x push/node && -r push/send.mjs ]]; then
       export BZN_ID_PUSH_FILE="$state/push.json" BZN_ID_PUSH_NODE="$PWD/push/node" BZN_ID_PUSH_SCRIPT="$PWD/push/send.mjs"
       if [[ -r "$state/firebase.json" ]]; then export BZN_ID_FIREBASE_FILE="$state/firebase.json"; fi
    fi
    if [[ -f "$state/oauth-google.json" ]]; then export BZN_ID_GOOGLE_OAUTH_FILE="$state/oauth-google.json"; fi
    if [[ -f "$state/oauth-facebook.json" ]]; then export BZN_ID_FACEBOOK_OAUTH_FILE="$state/oauth-facebook.json"; fi
    export BZN_ID_ACTIVE_KID=game-1 BZN_ID_OTP_KEY_FILE="$state/otp" BZN_ID_KEYS_FILE="$state/keys.json" BZN_ID_OTP_INBOX="$state/inbox"
    exec identity/bin/identity ;;
 migrate|rooms)
    export BZN_ROOM_DB_URL=jdbc:postgresql://127.0.0.1:3090/rooms BZN_ROOM_DB_USER=rooms
    export BZN_ROOM_DB_PASSWORD_FILE="$state/rooms" BZN_ROOM_BINDINGS="$(seq 6100 6115 | sed 's/$/:spy:0/' | paste -sd,)"
    export BZN_ROOM_NODE=games BZN_ROOM_CELL=games BZN_ROOM_REGION=games
    export BZN_ROOM_NATS_URLS="nats://$(cat "$state/token")@127.0.0.1:3091"
    # Cụm một nút. Ưu tiên TURN khi đã có cấu hình, dùng tiếng qua WSS khi chưa có TURN.
    export BZN_VOICE_SOCKET=1
    if [[ -f "$state/cloudflare-turn" ]]; then
       export BZN_VOICE_CLOUDFLARE_FILE="$state/cloudflare-turn"
    fi
    if [[ -f "$state/turn-secret" || -f "$state/turn-urls" ]]; then
       export BZN_VOICE_TURN_SECRET_FILE="$state/turn-secret" BZN_VOICE_TURN_URLS="$(cat "$state/turn-urls")"
    fi
    mode=room
    if [[ $1 == migrate ]]; then mode=room-migrate; fi
    exec java --enable-native-access=ALL-UNNAMED -cp 'cell/lib/*' bzn.cell.WalletMain "$mode" ;;
 gateway)
    export BZN_GW_JWKS_FILE="$state/public.json" BZN_GW_PORT=3089 BZN_GW_GATEWAY_ID=games
    export BZN_GW_NATS_URL="nats://$(cat "$state/token")@127.0.0.1:3091"
    export BZN_GW_REGION=games BZN_GW_IO_THREADS=2 BZN_GW_MAX_CONNECTIONS=512
    exec gateway/bin/gateway ;;
 web)
    exec /usr/sbin/nginx -p "$PWD/" -c games.conf -e stderr -g 'daemon off;' ;;
 *) exit 2 ;;
esac
