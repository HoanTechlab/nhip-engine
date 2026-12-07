#!/usr/bin/env bash
set -euo pipefail
umask 077
printf '*:5432:replication:bzn:%s\n' "$(cat /run/bzn-password)" > /run/bzn-pgpass
chown postgres:postgres /run/bzn-pgpass
install -d -m 700 -o postgres -g postgres "$PGDATA"
if [[ ! -f "$PGDATA/PG_VERSION" ]]; then
    gosu postgres pg_basebackup --no-password --wal-method=stream --write-recovery-conf --pgdata="$PGDATA" \
        --dbname="host=$BZN_SOURCE port=5432 user=bzn passfile=/run/bzn-pgpass application_name=$BZN_REPLICA_NAME"
fi
exec gosu postgres postgres -D "$PGDATA" -c 'listen_addresses=*' -c synchronous_commit=on \
    -c "synchronous_standby_names=$BZN_SYNC" -c wal_keep_size=128MB
