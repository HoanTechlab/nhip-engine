#!/usr/bin/env bash
set -euo pipefail
umask 077

export PGCONNECT_TIMEOUT=1 PGOPTIONS='-c statement_timeout=1800 -c lock_timeout=1000' PGTZ=UTC
export PGPASSFILE=/run/dr-pgpass
printf '*:5432:journal:bzn:%s\n' "$(cat /run/bzn-password)" > "$PGPASSFILE"

function read_primary() {
    PGTARGETSESSIONATTRS=read-write timeout -k 1 4 psql -X -qAt -v ON_ERROR_STOP=1 -h "$BZN_DR_PRIMARY_HOSTS" -d journal -U bzn "$@"
}

function sample() {
    local source source_at source_timeline source_id standby replayed timeline system_id
    source="$(read_primary -c 'SELECT t.*, c.system_identifier FROM bzn_dr_tick() t CROSS JOIN pg_control_system() c')" || return
    IFS='|' read -r source_at source_timeline source_id <<<"$source"
    [[ -n "$source_at" && -n "$source_id" ]] || return 1
    standby="$(PGTARGETSESSIONATTRS=standby timeout -k 1 4 psql -X -qAt -h "$BZN_DR_STANDBY" -d journal -U bzn         -c "SELECT h.written_at, h.timeline, c.system_identifier FROM dr_heartbeat h CROSS JOIN pg_control_system() c
             WHERE pg_is_in_recovery() AND EXISTS (
                 SELECT 1 FROM pg_stat_wal_receiver r WHERE r.status='streaming' AND r.received_tli=h.timeline
             )")" || standby=''
    IFS='|' read -r replayed timeline system_id <<<"$standby"
    if [[ "$timeline" != "$source_timeline" || "$system_id" != "$source_id" ]]; then
        replayed=''
        timeline=''
    fi
    read_primary -v "observed=$source_at" -v "replayed=$replayed" -v "timeline=$timeline" <<'SQL'
SELECT bzn_dr_observe(:'observed'::timestamptz, nullif(:'replayed','')::timestamptz, nullif(:'timeline','')::integer);
SELECT bzn_dr_admission_state();
SQL
}

previous=''
while true; do
    state="$(sample | tail -n 1)" || state='unavailable'
    if [[ "$state" != "$previous" ]]; then
        printf 'DR admission: %s\n' "$state"
        previous="$state"
    fi
    sleep 1
done
