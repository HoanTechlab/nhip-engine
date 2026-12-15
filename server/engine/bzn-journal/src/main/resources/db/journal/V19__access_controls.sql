CREATE TABLE player_access (
    user_id bigint PRIMARY KEY CHECK(user_id>0),
    suspended boolean NOT NULL,
    revoked_ms bigint NOT NULL
);
CREATE TABLE engine_control_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor name NOT NULL DEFAULT session_user,
    area text NOT NULL CHECK(area IN ('PLAYER','ROOM')),
    target bigint NOT NULL CHECK(target>0),
    action text NOT NULL,
    reason text NOT NULL CHECK(length(trim(reason)) BETWEEN 1 AND 240),
    processed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
ALTER TABLE room_module ADD COLUMN closed_at timestamptz;
ALTER TABLE room_module ADD CONSTRAINT closed_rejects_entry CHECK(closed_at IS NULL OR NOT accepting);

CREATE FUNCTION bzn_player_allowed(p_user bigint,p_issued bigint) RETURNS boolean
LANGUAGE sql STABLE AS $$
    SELECT p_user>0 AND NOT EXISTS(SELECT FROM player_access
        WHERE user_id=p_user AND (suspended OR coalesce(p_issued,0)<=revoked_ms))
$$;

-- Thao tác thay đổi ghế và tin nhắn giữ khóa chung tới lúc commit.
CREATE FUNCTION bzn_lock_player(p_user bigint,p_issued bigint) RETURNS boolean
LANGUAGE plpgsql VOLATILE AS $$
BEGIN
    PERFORM pg_advisory_xact_lock_shared(hashtextextended('player-access:' || p_user::text,0));
    RETURN bzn_player_allowed(p_user,p_issued);
END
$$;

-- Chủ dữ liệu cấp EXECUTE riêng cho vai trò vận hành, không dùng quyền của dịch vụ trò chơi.
CREATE FUNCTION bzn_control_player(p_user bigint,p_action text,p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    moment bigint := floor(extract(epoch FROM clock_timestamp())*1000);
BEGIN
    IF p_action IS NULL OR p_action NOT IN ('SUSPEND','RESTORE','REVOKE') THEN RAISE EXCEPTION 'invalid action'; END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('player-access:' || p_user::text,0));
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
REVOKE ALL ON FUNCTION bzn_control_player(bigint,text,text) FROM PUBLIC;

CREATE VIEW engine_room_status AS
SELECT m.room_id,m.module_id,m.accepting,m.closed_at,h.owner_node,h.owner_epoch,h.last_seq,
    (SELECT count(*) FROM lobby_seat s WHERE s.room_id=m.room_id AND s.released_ms IS NULL
        AND (s.confirmed OR s.expires_ms>extract(epoch FROM statement_timestamp())*1000)) AS seats,
    (SELECT count(*) FROM duel_entry e WHERE e.room_id=m.room_id AND e.phase NOT IN ('CLOSED','DECLINED')) AS active_entries,
    (SELECT count(*) FROM duel_hand d WHERE d.room_id=m.room_id AND NOT d.settled) AS pending_hands
FROM room_module m JOIN room_head h USING(room_id);

CREATE FUNCTION bzn_control_room(p_room bigint,p_action text,p_notice text,p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    state engine_room_status%ROWTYPE;
BEGIN
    IF p_action IS NULL OR p_action NOT IN ('DRAIN','OPEN','CLOSE') THEN RAISE EXCEPTION 'invalid action'; END IF;
    PERFORM FROM room_seating WHERE room_id=p_room FOR UPDATE;
    PERFORM FROM room_module WHERE room_id=p_room FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'unknown room'; END IF;
    IF p_action='CLOSE' THEN
        PERFORM FROM room_head WHERE room_id=p_room FOR UPDATE;
        SELECT * INTO STRICT state FROM engine_room_status WHERE room_id=p_room;
        -- Không suy ra đã hết khoản dở từ số người trực tuyến.
        IF state.accepting OR state.owner_node IS NOT NULL OR state.seats+state.active_entries+state.pending_hands>0
            OR (state.last_seq>0 AND NOT EXISTS (SELECT FROM room_journal
                WHERE room_id=p_room AND seq=state.last_seq AND kind=4 AND owner_epoch=state.owner_epoch)) THEN
            RAISE EXCEPTION 'room not drained';
        END IF;
    END IF;
    UPDATE room_module SET accepting=p_action='OPEN',notice=p_notice,
        closed_at=CASE WHEN p_action='CLOSE' THEN clock_timestamp() END WHERE room_id=p_room;
    IF p_action='DRAIN' THEN
        UPDATE lobby_seat SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)
            WHERE room_id=p_room AND released_ms IS NULL AND (NOT confirmed OR NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room));
        UPDATE duel_entry SET leave_requested=true WHERE room_id=p_room AND phase IN ('FUNDING','READY');
    END IF;
    INSERT INTO engine_control_audit(area,target,action,reason) VALUES('ROOM',p_room,p_action,p_reason);
END
$$;
REVOKE ALL ON FUNCTION bzn_control_room(bigint,text,text,text) FROM PUBLIC;
