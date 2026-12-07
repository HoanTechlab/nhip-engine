-- Mỗi nhóm journal chọn một ô ưu tiên và một ô dự phòng. Ô đang chạy được giữ khi còn node hợp lệ.
CREATE TABLE room_placement (
    room_id bigint PRIMARY KEY REFERENCES room_head(room_id),
    journal_group text NOT NULL,
    preferred_cell text NOT NULL,
    standby_cell text NOT NULL,
    active_cell text,
    placement_epoch bigint NOT NULL DEFAULT 0,
    CHECK (preferred_cell <> standby_cell),
    CHECK (active_cell IN (preferred_cell, standby_cell))
);

CREATE INDEX node_lease_by_cell ON node_lease (cell, expires_at);

CREATE FUNCTION bzn_place_room(p_room bigint, p_group text, p_preferred text, p_standby text) RETURNS boolean
LANGUAGE plpgsql AS $$
DECLARE
    installed boolean;
    current_cell text;
BEGIN
    SELECT l.cell INTO current_cell
    FROM room_head h
    LEFT JOIN node_lease l ON l.node_id = h.owner_node AND l.expires_at > clock_timestamp()
    WHERE h.room_id = p_room
    FOR UPDATE OF h;
    INSERT INTO room_placement (room_id, journal_group, preferred_cell, standby_cell, active_cell, placement_epoch)
    VALUES (p_room, p_group, p_preferred, p_standby,
            CASE WHEN current_cell IN (p_preferred, p_standby) THEN current_cell END,
            CASE WHEN current_cell IN (p_preferred, p_standby) THEN 1 ELSE 0 END)
    ON CONFLICT (room_id) DO UPDATE SET journal_group = excluded.journal_group
    WHERE room_placement.journal_group = excluded.journal_group
      AND room_placement.preferred_cell = excluded.preferred_cell
      AND room_placement.standby_cell = excluded.standby_cell
    RETURNING true INTO installed;
    RETURN coalesce(installed, false);
END
$$;

CREATE FUNCTION bzn_room_eligible_cell(p_room bigint) RETURNS text
LANGUAGE sql STABLE AS $$
    SELECT candidate.cell
    FROM room_placement p
    CROSS JOIN LATERAL (VALUES (p.active_cell, 0), (p.preferred_cell, 1), (p.standby_cell, 2)) candidate(cell, priority)
    WHERE p.room_id = p_room
      AND EXISTS (SELECT 1 FROM node_lease l WHERE l.cell = candidate.cell AND l.expires_at > statement_timestamp())
    ORDER BY candidate.priority
    LIMIT 1
$$;

CREATE OR REPLACE FUNCTION bzn_rooms_to_claim(p_node text)
    RETURNS TABLE (room_id bigint, owner_node text, owner_epoch bigint, last_seq bigint)
LANGUAGE sql STABLE AS $$
    SELECT h.room_id, h.owner_node, h.owner_epoch, h.last_seq
    FROM room_head h
    LEFT JOIN node_lease l ON l.node_id = h.owner_node
    LEFT JOIN room_placement p ON p.room_id = h.room_id
    WHERE (h.owner_node IS NULL OR h.owner_node = p_node OR l.node_id IS NULL OR l.expires_at <= statement_timestamp())
      AND (p.room_id IS NULL OR EXISTS (
          SELECT 1 FROM node_lease me
          WHERE me.node_id = p_node AND me.expires_at > statement_timestamp()
            AND me.cell = bzn_room_eligible_cell(h.room_id)
      ))
    ORDER BY h.room_id
$$;

-- Khoá room_head trước khi chọn ô và tăng cả hai thế hệ trong cùng giao dịch.
CREATE OR REPLACE FUNCTION bzn_room_fence(p_room bigint, p_node text, p_seen_epoch bigint) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    previous_owner text;
    next_cell text;
    new_epoch bigint;
BEGIN
    INSERT INTO room_head (room_id) VALUES (p_room) ON CONFLICT (room_id) DO NOTHING;
    SELECT owner_node INTO previous_owner
    FROM room_head
    WHERE room_id = p_room AND owner_epoch = p_seen_epoch
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    IF EXISTS (SELECT 1 FROM room_placement WHERE room_id = p_room) THEN
        next_cell := bzn_room_eligible_cell(p_room);
        IF NOT EXISTS (SELECT 1 FROM node_lease
                       WHERE node_id = p_node AND cell = next_cell AND expires_at > clock_timestamp())
           OR (previous_owner IS DISTINCT FROM p_node AND EXISTS (
               SELECT 1 FROM node_lease WHERE node_id = previous_owner AND expires_at > clock_timestamp()
           )) THEN
            RETURN NULL;
        END IF;
        UPDATE room_placement
           SET active_cell = next_cell, placement_epoch = placement_epoch + 1
         WHERE room_id = p_room AND active_cell IS DISTINCT FROM next_cell;
    END IF;
    UPDATE room_head
       SET owner_node = p_node, owner_epoch = owner_epoch + 1, updated_at = clock_timestamp()
     WHERE room_id = p_room
    RETURNING owner_epoch INTO new_epoch;
    RETURN new_epoch;
END
$$;

-- Chủ cũ không được nối thêm sự kiện sau khi hết lease, kể cả khi ô mới chưa tăng owner_epoch.
CREATE OR REPLACE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                             p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    new_seq bigint;
BEGIN
    UPDATE room_head h
       SET last_seq = h.last_seq + 1, updated_at = clock_timestamp()
     WHERE h.room_id = p_room AND h.owner_epoch = p_epoch AND h.last_seq = p_expected_seq
       AND NOT EXISTS (SELECT 1 FROM room_placement p WHERE p.room_id = p_room AND NOT EXISTS (
           SELECT 1 FROM node_lease l
           WHERE l.node_id = h.owner_node AND l.cell = p.active_cell AND l.expires_at > clock_timestamp()
       ))
    RETURNING h.last_seq INTO new_seq;
    IF new_seq IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO room_journal (day, room_id, seq, owner_epoch, record_id, kind, payload)
    VALUES (bzn_utc_today(), p_room, new_seq, p_epoch, p_record, p_kind, p_payload);
    RETURN new_seq;
END
$$;
