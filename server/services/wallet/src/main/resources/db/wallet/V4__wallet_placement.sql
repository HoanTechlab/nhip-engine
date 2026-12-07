-- Phân công tự động trong một sổ ví vật lý. Dùng thời gian của PostgreSQL.
CREATE TABLE wallet_worker (
    node_id text PRIMARY KEY,
    expires_at timestamptz NOT NULL
);

-- NULL báo lần phân công trước còn phân vùng bị một giao dịch giữ khoá.
CREATE TABLE wallet_placement (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    members text[]
);
INSERT INTO wallet_placement (singleton) VALUES (true);

CREATE FUNCTION bzn_wallet_reconcile() RETURNS integer
LANGUAGE plpgsql AS $$
DECLARE
    active text[];
    total_needed integer;
    total_moved integer;
BEGIN
    IF NOT pg_try_advisory_xact_lock(1113214451, 1) THEN
        RETURN 0;
    END IF;
    SELECT coalesce(array_agg(node_id ORDER BY node_id COLLATE "C"), ARRAY[]::text[])
    INTO active
    FROM wallet_worker
    WHERE expires_at > statement_timestamp();

    IF active = (SELECT members FROM wallet_placement WHERE singleton) THEN
        RETURN 0;
    END IF;
    WITH desired AS MATERIALIZED (
        SELECT h.partition_id, winner.node_id
        FROM partition_head h
        LEFT JOIN LATERAL (
            SELECT node_id
            FROM unnest(active) AS workers(node_id)
            ORDER BY md5(node_id || ':' || h.partition_id::text) COLLATE "C" DESC, node_id COLLATE "C"
            LIMIT 1
        ) winner ON true
        WHERE h.owner_node IS DISTINCT FROM winner.node_id
    ), available AS (
        SELECT h.partition_id, desired.node_id
        FROM partition_head h
        JOIN desired USING (partition_id)
        ORDER BY h.partition_id
        LIMIT 128
        FOR UPDATE OF h SKIP LOCKED
    ), moved AS (
        UPDATE partition_head h
           SET owner_node = available.node_id, owner_epoch = h.owner_epoch + 1, updated_at = clock_timestamp()
          FROM available
         WHERE h.partition_id = available.partition_id
         RETURNING h.partition_id
    )
    SELECT (SELECT count(*) FROM desired), (SELECT count(*) FROM moved)
    INTO total_needed, total_moved;

    UPDATE wallet_placement
       SET members = CASE WHEN total_needed = total_moved THEN active END
     WHERE singleton;
    DELETE FROM wallet_worker WHERE expires_at < statement_timestamp() - interval '1 hour';
    RETURN total_moved;
END
$$;
