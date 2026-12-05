# shellcheck shell=bash
# Hàm dùng nội bộ từ bench.sh; không mở cổng, không ghi biến môi trường vào bản ghi JFR.

profile_run() (
  local db=$1 seconds=$2
  shift 2
  local prefix="$STATE/runs/$db" cfg="$STATE/wallet-waits.jfc" id sampler='' result=0
  install -m 0644 "$(dirname "$0")/wallet-waits.jfc" "$cfg" || return
  id=$(docker create --mount "type=bind,source=$cfg,target=/tmp/wallet-waits.jfc,readonly" \
    -e 'JAVA_TOOL_OPTIONS=-XX:StartFlightRecording=settings=/tmp/wallet-waits.jfc,filename=/tmp/wallet-waits.jfr,dumponexit=true,maxsize=32m' \
    "$@") || return
  trap 'if [ -n "$sampler" ]; then kill "$sampler" 2>/dev/null || :; fi; docker rm -f "$id" >/dev/null 2>&1 || :' EXIT

  # Một kết nối chỉ đọc trên DB bzn, có giới hạn số mẫu, chỉ quan sát các phiên đang chạy trong DB của lượt đo.
  docker exec -i "$PRIMARY" psql -U bzn -d bzn -XAtq -v ON_ERROR_STOP=1 > "$prefix.waits.log" <<SQL &
SELECT extract(epoch FROM statement_timestamp())::numeric(16,3),
       coalesce(wait_event_type, 'runnable') || '/' || coalesce(wait_event, '-'), count(*)
FROM pg_stat_activity
WHERE datname = '$db' AND backend_type = 'client backend' AND state = 'active'
GROUP BY 2 ORDER BY 2;
\watch i=0.2 c=$((seconds * 5 + 20))
SQL
  sampler=$!
  docker start -a "$id" > "$prefix.log" 2>&1 || result=$?
  [ "$result" -eq 0 ] && [ "$(docker inspect --format '{{.State.ExitCode}}' "$id")" -eq 0 ] || return 1
  wait "$sampler" || return
  sampler=''
  docker logs --timestamps "$id" > "$prefix.time.log" 2>&1 || return
  docker cp "$id:/tmp/wallet-waits.jfr" "$prefix.jfr" >/dev/null || return
  log "JFR và mẫu chờ PostgreSQL đã lưu bên cạnh log của $db"
)
