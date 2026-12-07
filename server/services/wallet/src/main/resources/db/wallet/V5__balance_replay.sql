-- Dòng outbox có thể được giữ để phát lại với đúng mã sự kiện.
ALTER TABLE outbox ADD COLUMN delivery_epoch bigint NOT NULL DEFAULT 0;

CREATE TABLE wallet_balance_replay (
    replay_id uuid PRIMARY KEY,
    from_event uuid NOT NULL,
    through_event uuid,
    last_event uuid,
    queued bigint NOT NULL DEFAULT 0,
    completed boolean NOT NULL DEFAULT false
);

-- Lập mốc đích ở lần gọi đầu. Tăng delivery_epoch để ACK muộn từ stream cũ không thể xoá lượt phát lại.
CREATE FUNCTION bzn_wallet_replay_balances(p_replay uuid, p_from timestamptz, p_limit integer)
RETURNS TABLE (queued bigint, completed boolean)
LANGUAGE plpgsql AS $$
DECLARE
    lower_id uuid := bzn_uuid7_lower_bound(p_from);
    job wallet_balance_replay%ROWTYPE;
    moved bigint;
    cursor_id uuid;
BEGIN
    IF p_from IS NULL OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 5000 THEN
        RAISE EXCEPTION 'Phạm vi phát lại số dư không hợp lệ';
    END IF;
    INSERT INTO wallet_balance_replay (replay_id, from_event, through_event)
    SELECT p_replay, lower_id, (
        SELECT event_id FROM outbox
        WHERE event_id >= lower_id AND topic = 'balance-batch'
        ORDER BY event_id DESC LIMIT 1
    )
    WHERE NOT EXISTS (SELECT 1 FROM wallet_balance_replay WHERE replay_id = p_replay)
    ON CONFLICT (replay_id) DO NOTHING;

    SELECT * INTO job FROM wallet_balance_replay WHERE replay_id = p_replay FOR UPDATE;
    IF job.from_event <> lower_id THEN
        RAISE EXCEPTION 'Mã phát lại đã gắn với mốc thời gian khác';
    END IF;
    IF job.completed THEN
        RETURN QUERY SELECT job.queued, job.completed;
        RETURN;
    END IF;

    WITH next_batch AS (
        SELECT event_id FROM outbox
        WHERE event_id >= job.from_event AND event_id <= job.through_event AND topic = 'balance-batch'
          AND (job.last_event IS NULL OR event_id > job.last_event)
        ORDER BY event_id
        LIMIT p_limit
    ), requeued AS (
        UPDATE outbox o
           SET published_at = NULL, delivery_epoch = o.delivery_epoch + 1
          FROM next_batch b
         WHERE o.event_id = b.event_id
        RETURNING o.event_id
    )
    SELECT (SELECT count(*) FROM requeued), (SELECT event_id FROM requeued ORDER BY event_id DESC LIMIT 1)
    INTO moved, cursor_id;

    UPDATE wallet_balance_replay r
       SET last_event = coalesce(cursor_id, r.last_event), queued = r.queued + moved,
           completed = moved < p_limit OR cursor_id = r.through_event
     WHERE r.replay_id = p_replay
    RETURNING r.queued, r.completed INTO queued, completed;
    RETURN NEXT;
END
$$;
