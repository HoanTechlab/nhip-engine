-- DRAIN khác với tạm khóa nhận người. Chỉ DRAIN mới yêu cầu chủ nhả phòng.
ALTER TABLE room_module ADD COLUMN draining boolean NOT NULL DEFAULT false;
ALTER TABLE room_module ADD CONSTRAINT drain_rejects_entry CHECK(NOT draining OR NOT accepting);

-- HANDOFF_READY cũ chỉ nói có thể chuyển chủ. Dấu 01 01 còn xác nhận không nợ vé giữ.
CREATE FUNCTION bzn_room_drained(p_room bigint,p_epoch bigint,p_seq bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
    SELECT p_seq=0 OR EXISTS(SELECT 1 FROM room_journal WHERE room_id=p_room AND owner_epoch=p_epoch
        AND seq=p_seq AND kind=4 AND payload=decode('0101','hex'))
$$;

CREATE OR REPLACE FUNCTION bzn_rooms_to_claim(p_node text)
    RETURNS TABLE (room_id bigint, owner_node text, owner_epoch bigint, last_seq bigint)
LANGUAGE sql STABLE AS $$
    SELECT h.room_id, h.owner_node, h.owner_epoch, h.last_seq
    FROM room_head h
    LEFT JOIN node_lease l ON l.node_id = h.owner_node
    LEFT JOIN room_placement p ON p.room_id = h.room_id
    LEFT JOIN room_module m ON m.room_id=h.room_id
    WHERE m.closed_at IS NULL
      AND NOT (coalesce(m.draining,false) AND h.owner_node IS NULL
               AND bzn_room_drained(h.room_id,h.owner_epoch,h.last_seq))
      AND (h.owner_node IS NULL OR h.owner_node = p_node OR l.node_id IS NULL OR l.expires_at <= statement_timestamp())
      AND (p.room_id IS NULL OR EXISTS (
          SELECT 1 FROM node_lease me
          WHERE me.node_id = p_node AND me.expires_at > statement_timestamp()
            AND me.cell = bzn_room_eligible_cell(h.room_id)
      ))
    ORDER BY h.room_id
$$;

-- Khoá room_head trước khi chọn ô và tăng cả hai thế hệ trong cùng giao dịch.
CREATE OR REPLACE FUNCTION bzn_room_fence_owned(p_room bigint, p_node text, p_seen_epoch bigint) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    previous_owner text;
    next_cell text;
    new_epoch bigint;
    drain boolean;
    closed timestamptz;
    current_seq bigint;
BEGIN
    -- Cùng thứ tự khóa với CLOSE. Không dựa vào kết quả quét có thể đã cũ.
    SELECT draining,closed_at INTO drain,closed FROM room_module WHERE room_id=p_room FOR SHARE;
    IF closed IS NOT NULL THEN RETURN NULL; END IF;
    INSERT INTO room_head (room_id) VALUES (p_room) ON CONFLICT (room_id) DO NOTHING;
    SELECT owner_node,last_seq INTO previous_owner,current_seq
    FROM room_head
    WHERE room_id = p_room AND owner_epoch = p_seen_epoch
    FOR UPDATE;

    IF NOT FOUND OR (drain AND previous_owner IS NULL AND bzn_room_drained(p_room,p_seen_epoch,current_seq)) THEN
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
CREATE OR REPLACE FUNCTION bzn_journal_append_owned(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                             p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    new_seq bigint;
BEGIN
    UPDATE room_head h
       SET last_seq = h.last_seq + 1, updated_at = clock_timestamp()
     WHERE h.room_id = p_room AND h.owner_node IS NOT NULL AND h.owner_epoch = p_epoch AND h.last_seq = p_expected_seq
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

CREATE OR REPLACE FUNCTION bzn_control_player(p_user bigint,p_action text,p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    moment bigint;
BEGIN
    IF p_action IS NULL OR p_action NOT IN ('SUSPEND','RESTORE','REVOKE') THEN RAISE EXCEPTION 'invalid action'; END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('player-access:' || p_user::text,0));
    -- Thời điểm có quyền thu hồi là sau khi chờ các lệnh đã nhận nhả khóa.
    moment := floor(extract(epoch FROM clock_timestamp())*1000);
    INSERT INTO player_access AS p VALUES(p_user,p_action='SUSPEND',moment)
    ON CONFLICT(user_id) DO UPDATE SET suspended=CASE WHEN p_action='REVOKE' THEN p.suspended ELSE excluded.suspended END,
        revoked_ms=greatest(p.revoked_ms,excluded.revoked_ms);
    IF p_action='SUSPEND' THEN
        UPDATE lobby_seat s SET released_ms=moment WHERE user_id=p_user AND released_ms IS NULL
            AND NOT EXISTS(SELECT FROM duel_entry e WHERE e.reservation_id=s.reservation_id AND e.phase NOT IN ('CLOSED','DECLINED'));
        UPDATE duel_entry SET leave_requested=true WHERE player=p_user AND phase IN ('FUNDING','READY');
    END IF;
    INSERT INTO engine_control_audit(area,target,action,reason) VALUES('PLAYER',p_user,p_action,p_reason);
END
$$;

CREATE OR REPLACE FUNCTION bzn_control_room(p_room bigint,p_action text,p_notice text,p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    state engine_room_status%ROWTYPE;
BEGIN
    IF p_action IS NULL OR p_action NOT IN ('DRAIN','OPEN','CLOSE') THEN RAISE EXCEPTION 'invalid action'; END IF;
    PERFORM FROM room_seating WHERE room_id=p_room FOR UPDATE;
    PERFORM FROM room_module WHERE room_id=p_room FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'unknown room'; END IF;
    IF p_action='DRAIN' AND EXISTS(SELECT FROM room_module WHERE room_id=p_room AND closed_at IS NOT NULL) THEN
        RAISE EXCEPTION 'room already closed';
    END IF;
    IF p_action='CLOSE' THEN
        PERFORM FROM room_head WHERE room_id=p_room FOR UPDATE;
        SELECT * INTO STRICT state FROM engine_room_status WHERE room_id=p_room;
        -- Không suy ra đã hết khoản dở từ số người trực tuyến.
        IF state.accepting OR state.owner_node IS NOT NULL OR state.seats+state.active_entries+state.pending_hands>0
            OR NOT bzn_room_drained(p_room,state.owner_epoch,state.last_seq) THEN
            RAISE EXCEPTION 'room not drained';
        END IF;
    END IF;
    UPDATE room_module SET accepting=p_action='OPEN',draining=p_action='DRAIN',notice=p_notice,
        closed_at=CASE WHEN p_action='CLOSE' THEN clock_timestamp() END WHERE room_id=p_room;
    IF p_action='DRAIN' THEN
        UPDATE lobby_seat SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)
            WHERE room_id=p_room AND released_ms IS NULL AND (NOT confirmed OR NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room));
        UPDATE duel_entry SET leave_requested=true WHERE room_id=p_room AND phase IN ('FUNDING','READY');
    END IF;
    INSERT INTO engine_control_audit(area,target,action,reason) VALUES('ROOM',p_room,p_action,p_reason);
END
$$;
