-- Node còn sống và phòng cần người nhận (S1). Hạn lease tính bằng đồng hồ của DB, không dùng đồng hồ node.

-- Gia hạn (hoặc tạo) lease của node; trả thời điểm hết hạn mới.
CREATE FUNCTION bzn_node_renew(p_node text, p_cell text, p_ttl_ms int) RETURNS timestamptz
LANGUAGE sql AS $$
    INSERT INTO node_lease (node_id, cell, expires_at, renewed_at)
    VALUES (p_node, p_cell, clock_timestamp() + make_interval(secs => p_ttl_ms / 1000.0), clock_timestamp())
    ON CONFLICT (node_id) DO UPDATE
        SET cell = excluded.cell, expires_at = excluded.expires_at, renewed_at = excluded.renewed_at
    RETURNING expires_at
$$;

-- Node còn hạn lease trong một ô.
CREATE FUNCTION bzn_live_nodes(p_cell text) RETURNS SETOF text
LANGUAGE sql STABLE AS $$
    SELECT node_id FROM node_lease WHERE cell = p_cell AND expires_at > clock_timestamp() ORDER BY node_id
$$;

-- Phòng cần nhận: chưa có chủ, hoặc chủ đã hết lease (hoặc không còn dòng lease), hoặc chủ chính là p_node
-- (node vừa khởi động lại, mất phòng trong bộ nhớ). Trả kèm chủ và thế hệ hiện tại để rào.
CREATE FUNCTION bzn_rooms_to_claim(p_node text)
    RETURNS TABLE (room_id bigint, owner_node text, owner_epoch bigint, last_seq bigint)
LANGUAGE sql STABLE AS $$
    SELECT h.room_id, h.owner_node, h.owner_epoch, h.last_seq
      FROM room_head h
      LEFT JOIN node_lease l ON l.node_id = h.owner_node
     WHERE h.owner_node IS NULL
        OR h.owner_node = p_node
        OR l.node_id IS NULL
        OR l.expires_at <= clock_timestamp()
     ORDER BY h.room_id
$$;

-- Trả phòng sau khi trao có kế hoạch: bỏ chủ nhưng GIỮ thế hệ; node được chọn rào với thế hệ này để nhận.
-- Chỉ chủ đúng thế hệ mới trả được.
CREATE FUNCTION bzn_room_release(p_room bigint, p_node text, p_epoch bigint) RETURNS boolean
LANGUAGE sql AS $$
    WITH r AS (
        UPDATE room_head SET owner_node = NULL, updated_at = clock_timestamp()
         WHERE room_id = p_room AND owner_node = p_node AND owner_epoch = p_epoch
        RETURNING 1
    )
    SELECT EXISTS (SELECT 1 FROM r)
$$;

-- Tạo phòng mới chưa có chủ (thế hệ 0).
CREATE FUNCTION bzn_room_create(p_room bigint) RETURNS void
LANGUAGE sql AS $$
    INSERT INTO room_head (room_id) VALUES (p_room) ON CONFLICT (room_id) DO NOTHING
$$;

-- Mỗi bản ghi có mã riêng (UUIDv7) để chủ phòng nhận ra bản ghi của chính mình sau một lần ghi không rõ kết quả.
ALTER TABLE room_journal ADD COLUMN record_id uuid;

DROP FUNCTION bzn_journal_append(bigint, bigint, bigint, smallint, bytea);

-- Ghi một sự kiện có rào: chỉ thành công khi owner_epoch = p_epoch và last_seq = p_expected_seq.
-- Trả seq mới; NULL nghĩa là đã mất quyền ghi hoặc lệch seq.
CREATE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                   p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    new_seq bigint;
BEGIN
    UPDATE room_head
       SET last_seq = last_seq + 1, updated_at = clock_timestamp()
     WHERE room_id = p_room AND owner_epoch = p_epoch AND last_seq = p_expected_seq
    RETURNING last_seq INTO new_seq;
    IF new_seq IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO room_journal (day, room_id, seq, owner_epoch, record_id, kind, payload)
    VALUES (bzn_utc_today(), p_room, new_seq, p_epoch, p_record, p_kind, p_payload);
    RETURN new_seq;
END
$$;
