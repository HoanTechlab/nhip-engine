-- Một phòng được cấp từ danh mục đã gắn luật và ghế. Mỗi lần mở nhóm có mã riêng.
CREATE TABLE hosted_room (
    room_id bigint PRIMARY KEY REFERENCES room_seating,
    group_id uuid NOT NULL DEFAULT uuidv7(),
    season text NOT NULL DEFAULT '' CHECK(season='' OR season ~ '^[A-Za-z0-9_-]{1,32}$'),
    chat_floor bigint NOT NULL DEFAULT 0,
    host_id bigint CHECK(host_id>0),
    invite_only boolean NOT NULL DEFAULT false,
    idle_seconds int NOT NULL DEFAULT 300 CHECK(idle_seconds BETWEEN 1 AND 86400),
    last_match bigint NOT NULL DEFAULT 0,
    active boolean NOT NULL DEFAULT false,
    abandon_at timestamptz,
    revision bigint NOT NULL DEFAULT 0,
    published bigint NOT NULL DEFAULT 0
);
CREATE TABLE hosted_member (
    room_id bigint REFERENCES hosted_room,
    user_id bigint CHECK(user_id>0),
    membership_id uuid NOT NULL DEFAULT uuidv7(),
    nickname text NOT NULL CHECK(length(nickname) BETWEEN 1 AND 32),
    role text NOT NULL CHECK(role IN ('PLAYER','OBSERVER','LEFT','REMOVED')),
    ready boolean NOT NULL DEFAULT false,
    remove_after boolean NOT NULL DEFAULT false,
    idle_until timestamptz NOT NULL,
    PRIMARY KEY(room_id,user_id)
);
CREATE INDEX hosted_idle ON hosted_member(idle_until,room_id) WHERE role IN ('PLAYER','OBSERVER');
CREATE TABLE hosted_invite (
    invite_id uuid PRIMARY KEY DEFAULT uuidv7(),
    room_id bigint NOT NULL REFERENCES hosted_room,
    target_id bigint CHECK(target_id>0),
    role text NOT NULL CHECK(role IN ('PLAYER','OBSERVER')),
    secret_hash bytea,
    expires_at timestamptz NOT NULL,
    used_by bigint,
    revoked boolean NOT NULL DEFAULT false,
    CHECK((target_id IS NULL)=(secret_hash IS NOT NULL)),
    CHECK(octet_length(secret_hash)=32)
);
CREATE INDEX hosted_invites ON hosted_invite(room_id,expires_at) WHERE NOT revoked AND used_by IS NULL;
CREATE TABLE hosted_match (
    room_id bigint REFERENCES hosted_room,
    match_no bigint CHECK(match_no>0),
    group_id uuid NOT NULL,
    mode text NOT NULL CHECK(mode IN ('CASUAL','RANKED','WALLET')),
    season text NOT NULL,
    binding_id uuid,
    players bigint[] NOT NULL CHECK(cardinality(players) BETWEEN 2 AND 256),
    stage text NOT NULL DEFAULT 'PLAYING' CHECK(stage IN ('PLAYING','SETTLING','STOPPED','RESTARTED','FINISHED','ABANDONED')),
    version bigint NOT NULL DEFAULT 0,
    module_id text NOT NULL,
    rules_version int NOT NULL,
    private_state bytea CHECK(octet_length(private_state)<=32768),
    public_state bytea NOT NULL DEFAULT '' CHECK(octet_length(public_state)<=16384),
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz,
    PRIMARY KEY(room_id,match_no)
);
CREATE TABLE hosted_score (
    room_id bigint NOT NULL,
    match_no bigint NOT NULL,
    user_id bigint NOT NULL,
    points integer NOT NULL,
    PRIMARY KEY(room_id,match_no,user_id),
    FOREIGN KEY(room_id,match_no) REFERENCES hosted_match
);
CREATE TABLE hosted_standing (
    module_id text NOT NULL,
    rules_version int NOT NULL,
    season text NOT NULL CHECK(season<>''),
    user_id bigint NOT NULL CHECK(user_id>0 AND user_id<4611686018427387904),
    points bigint NOT NULL,
    played bigint NOT NULL,
    PRIMARY KEY(module_id,rules_version,season,user_id)
);
CREATE INDEX hosted_leaders ON hosted_standing(module_id,rules_version,season,points DESC,user_id);
CREATE TABLE hosted_action (
    action_id uuid PRIMARY KEY CHECK(uuid_extract_version(action_id)=7),
    room_id bigint NOT NULL,
    match_no bigint NOT NULL,
    user_id bigint NOT NULL,
    request_hash bytea NOT NULL,
    version bigint NOT NULL,
    reply bytea NOT NULL CHECK(octet_length(reply)<=16384),
    FOREIGN KEY(room_id,match_no) REFERENCES hosted_match
);
CREATE TABLE hosted_vote (
    vote_id uuid PRIMARY KEY DEFAULT uuidv7(),
    room_id bigint NOT NULL,
    match_no bigint NOT NULL,
    proposal text NOT NULL CHECK(proposal IN ('STOP','RESTART')),
    approvals bigint[] NOT NULL,
    deadline timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','REJECTED','EXPIRED','APPROVED','OBSOLETE')),
    rejected_by bigint,
    FOREIGN KEY(room_id,match_no) REFERENCES hosted_match
);
CREATE UNIQUE INDEX hosted_one_vote ON hosted_vote(room_id) WHERE status='OPEN';
CREATE TABLE hosted_removal (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room_id bigint NOT NULL REFERENCES hosted_room,
    user_id bigint NOT NULL,
    membership_id uuid NOT NULL,
    reason text NOT NULL,
    match_no bigint NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    sent boolean NOT NULL DEFAULT false
);
CREATE INDEX hosted_unsent ON hosted_removal(id) WHERE NOT sent;
CREATE INDEX hosted_abandon ON hosted_room(abandon_at) WHERE abandon_at IS NOT NULL;
CREATE INDEX hosted_vote_deadline ON hosted_vote(deadline) WHERE status='OPEN';
CREATE INDEX hosted_updates ON hosted_room(room_id) WHERE published<>revision;

-- Bật khi cấp phòng trống trước lúc mở dịch vụ. Người dùng không thể nhận chủ phòng công cộng tùy ý.
CREATE FUNCTION bzn_enable_hosted(p_room bigint,p_idle int DEFAULT 300,p_season text DEFAULT '') RETURNS void LANGUAGE plpgsql AS $$
DECLARE prior bigint;
BEGIN
    SELECT last_hand INTO prior FROM duel_table WHERE room_id=p_room FOR UPDATE;
    PERFORM FROM room_seating s JOIN room_module m USING(room_id)
      WHERE s.room_id=p_room AND m.archetype='state' AND s.capacity>=2 FOR UPDATE OF s;
    IF NOT FOUND OR EXISTS(SELECT FROM lobby_seat WHERE room_id=p_room AND released_ms IS NULL)
       OR EXISTS(SELECT FROM duel_entry WHERE room_id=p_room AND phase NOT IN ('CLOSED','DECLINED'))
       THEN RAISE EXCEPTION 'requires an empty seated room'; END IF;
    IF p_season<>'' AND prior IS NOT NULL THEN RAISE EXCEPTION 'ranked rooms cannot use wallet'; END IF;
    INSERT INTO hosted_room(room_id,idle_seconds,last_match,season) VALUES(p_room,p_idle,coalesce(prior,0),p_season);
END
$$;
REVOKE ALL ON FUNCTION bzn_enable_hosted(bigint,int,text) FROM PUBLIC;

-- Thứ tự khóa mọi nơi là bàn có tiền, quyền phòng, ghế. Hoạt động của phòng khác độc lập.
CREATE FUNCTION bzn_hosted_lock(p_room bigint) RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT FROM hosted_room WHERE room_id=p_room) THEN RETURN false; END IF;
    PERFORM FROM duel_table WHERE room_id=p_room FOR UPDATE;
    PERFORM FROM hosted_room WHERE room_id=p_room FOR UPDATE;
    RETURN FOUND;
END
$$;
CREATE FUNCTION bzn_hosted_touch(p_room bigint,p_user bigint) RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    UPDATE hosted_member m SET idle_until=clock_timestamp()+make_interval(secs=>h.idle_seconds)
        FROM hosted_room h WHERE h.room_id=p_room AND m.room_id=p_room AND m.user_id=p_user
        AND m.role IN ('PLAYER','OBSERVER') AND m.idle_until>clock_timestamp();
    RETURN FOUND;
END
$$;

-- Rời phòng không hủy trận, không xóa người khỏi danh sách đã chốt và không tự di chuyển tiền.
CREATE FUNCTION bzn_hosted_remove(p_room bigint,p_user bigint,p_reason text) RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE h hosted_room%ROWTYPE; membership uuid; successor bigint;
BEGIN
    IF NOT bzn_hosted_lock(p_room) THEN RETURN false; END IF;
    SELECT * INTO STRICT h FROM hosted_room WHERE room_id=p_room;
    IF p_reason NOT IN ('IDLE','EXIT','KICK','SCHEDULED') OR
       (p_reason IN ('KICK','SCHEDULED') AND h.active) OR
       (p_reason='KICK' AND p_user=h.host_id) THEN RETURN false; END IF;
    UPDATE hosted_member SET role=CASE WHEN p_reason IN ('KICK','SCHEDULED') THEN 'REMOVED' ELSE 'LEFT' END,
        ready=false,remove_after=remove_after AND h.active
        WHERE room_id=p_room AND user_id=p_user AND role IN ('PLAYER','OBSERVER')
        AND (p_reason<>'IDLE' OR idle_until<=clock_timestamp()) RETURNING membership_id INTO membership;
    IF NOT FOUND THEN RETURN false; END IF;
    UPDATE hosted_invite SET revoked=true WHERE room_id=p_room AND target_id=p_user AND used_by IS NULL;
    UPDATE duel_entry SET leave_requested=true WHERE room_id=p_room AND player=p_user AND phase IN ('READY','FUNDING');
    UPDATE lobby_seat s SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint
      WHERE s.room_id=p_room AND s.user_id=p_user AND s.released_ms IS NULL
        AND NOT EXISTS(SELECT FROM duel_entry e WHERE e.reservation_id=s.reservation_id
                       AND e.phase NOT IN ('CLOSED','DECLINED'))
        AND NOT EXISTS(SELECT FROM hosted_match a WHERE h.active AND a.room_id=p_room
                       AND a.match_no=h.last_match AND p_user=ANY(a.players));
    -- Còn người thi đấu thì chỉ bộ luật hoặc biểu quyết được kết thúc trận.
    IF h.active AND h.abandon_at IS NULL AND NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room)
       AND NOT EXISTS(SELECT FROM hosted_match a JOIN hosted_member m ON m.room_id=a.room_id
            AND m.user_id=ANY(a.players) WHERE a.room_id=p_room AND a.match_no=h.last_match
            AND m.role='PLAYER' AND m.idle_until>clock_timestamp()) THEN
        UPDATE hosted_room SET abandon_at=clock_timestamp()+make_interval(secs=>h.idle_seconds)
             WHERE room_id=p_room;
    END IF;
    INSERT INTO hosted_removal(room_id,user_id,membership_id,reason,match_no)
        VALUES(p_room,p_user,membership,p_reason,h.last_match);
    IF h.host_id=p_user THEN
        SELECT user_id INTO successor FROM hosted_member WHERE room_id=p_room
          AND role IN ('PLAYER','OBSERVER') AND idle_until>clock_timestamp() ORDER BY random() LIMIT 1;
        UPDATE hosted_room SET host_id=successor WHERE room_id=p_room;
        -- Lời mời của chủ cũ hết hiệu lực. Chủ mới giữ nguyên vai trò chơi hoặc quan sát.
        UPDATE hosted_invite SET revoked=true WHERE room_id=p_room AND used_by IS NULL AND NOT revoked;
    END IF;
    UPDATE hosted_room SET revision=revision+1 WHERE room_id=p_room;
    RETURN true;
END
$$;

-- Chạy dưới khóa phòng và kiểm lại hạn của từng người sau khi lấy khóa.
CREATE FUNCTION bzn_hosted_expire(p_room bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE u bigint; abandoned bigint;
BEGIN
    IF NOT bzn_hosted_lock(p_room) THEN RETURN; END IF;
    FOR u IN SELECT user_id FROM hosted_member WHERE room_id=p_room
            AND role IN ('PLAYER','OBSERVER') AND idle_until<=clock_timestamp() LOOP
        PERFORM bzn_hosted_remove(p_room,u,'IDLE');
    END LOOP;
    SELECT last_match INTO abandoned FROM hosted_room WHERE room_id=p_room AND active
        AND abandon_at<=clock_timestamp() AND NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room);
    IF FOUND THEN PERFORM bzn_hosted_end(p_room,abandoned,'ABANDONED'); END IF;
    UPDATE hosted_vote SET status='EXPIRED' WHERE room_id=p_room AND status='OPEN' AND deadline<=clock_timestamp();
    IF FOUND THEN UPDATE hosted_room SET revision=revision+1 WHERE room_id=p_room; END IF;
END
$$;

CREATE FUNCTION bzn_hosted_begin(p_room bigint,p_no bigint,p_players bigint[]) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    UPDATE hosted_room SET last_match=p_no,active=true,revision=revision+1
        WHERE room_id=p_room AND NOT active AND last_match+1=p_no;
    IF NOT FOUND OR cardinality(p_players)<>(SELECT count(*) FROM hosted_member WHERE room_id=p_room
           AND role='PLAYER' AND user_id=ANY(p_players) AND idle_until>clock_timestamp())
        THEN RAISE EXCEPTION 'invalid match or roster'; END IF;
    INSERT INTO hosted_match(room_id,match_no,group_id,players,module_id,rules_version,binding_id,season,mode)
        SELECT p_room,p_no,h.group_id,p_players,m.module_id,m.rules_version,m.binding_id,h.season,
            CASE WHEN h.season<>'' THEN 'RANKED' WHEN EXISTS(SELECT FROM duel_table WHERE room_id=p_room)
                  THEN 'WALLET' ELSE 'CASUAL' END FROM hosted_room h
        JOIN room_module m USING(room_id) WHERE h.room_id=p_room;
    UPDATE hosted_member SET ready=false WHERE room_id=p_room;
END
$$;
CREATE FUNCTION bzn_hosted_end(p_room bigint,p_no bigint,p_stage text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE target bigint;
BEGIN
    IF p_stage NOT IN ('STOPPED','RESTARTED','FINISHED','ABANDONED') THEN RAISE EXCEPTION 'invalid end'; END IF;
    UPDATE hosted_room SET active=false,abandon_at=NULL,revision=revision+1 WHERE room_id=p_room AND active AND last_match=p_no;
    IF NOT FOUND THEN RAISE EXCEPTION 'stale match'; END IF;
    UPDATE hosted_match SET stage=p_stage,ended_at=clock_timestamp(),private_state=NULL,
        public_state=CASE WHEN p_stage='FINISHED' THEN public_state ELSE '' END
        WHERE room_id=p_room AND match_no=p_no;
    UPDATE hosted_vote SET status='OBSOLETE' WHERE room_id=p_room AND status='OPEN';
    IF p_stage<>'RESTARTED' THEN
        FOR target IN SELECT user_id FROM hosted_member WHERE room_id=p_room AND remove_after LOOP
            IF NOT bzn_hosted_remove(p_room,target,'SCHEDULED') THEN
                UPDATE hosted_member SET role='REMOVED',remove_after=false
                    WHERE room_id=p_room AND user_id=target AND role='LEFT';
            END IF;
        END LOOP;
        UPDATE lobby_seat s SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint
            WHERE s.room_id=p_room AND s.released_ms IS NULL
              AND NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room)
              AND EXISTS(SELECT FROM hosted_member m WHERE m.room_id=p_room AND m.user_id=s.user_id
                         AND m.role IN ('LEFT','REMOVED'));
    END IF;
END
$$;

-- API dành cho bộ luật không tiền. Trạng thái công khai được kiểm phiên bản, chặn lệnh từ trận cũ.
CREATE FUNCTION bzn_match_update(p_room bigint,p_match bigint,p_version bigint,p_user bigint,p_state bytea,p_private bytea,p_final boolean)
RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    PERFORM FROM hosted_room WHERE room_id=p_room AND active AND last_match=p_match FOR UPDATE;
    IF NOT FOUND OR EXISTS(SELECT FROM duel_table WHERE room_id=p_room) THEN RETURN false; END IF;
    PERFORM FROM hosted_match WHERE room_id=p_room AND match_no=p_match AND version=p_version
        AND stage='PLAYING' AND (p_user IS NULL OR p_user=ANY(players));
    IF NOT FOUND THEN RETURN false; END IF;
    IF p_user IS NOT NULL AND NOT bzn_hosted_touch(p_room,p_user) THEN RETURN false; END IF;
    UPDATE hosted_match SET version=version+1,public_state=p_state,private_state=p_private WHERE room_id=p_room AND match_no=p_match;
    UPDATE hosted_room SET revision=revision+1 WHERE room_id=p_room;
    IF p_final THEN PERFORM bzn_hosted_end(p_room,p_match,'FINISHED'); END IF;
    RETURN true;
END
$$;
REVOKE ALL ON FUNCTION bzn_match_update(bigint,bigint,bigint,bigint,bytea,bytea,boolean) FROM PUBLIC;

-- Bộ nối bàn có ký quỹ. Một lần mua chỗ chỉ có một kết quả cuối cùng.
ALTER TABLE duel_hand ADD COLUMN void_reason text CHECK(void_reason IN ('STOP','RESTART'));
ALTER TABLE duel_hand ADD CONSTRAINT hosted_void_zero CHECK(void_reason IS NULL OR
    (change_a IS NOT DISTINCT FROM 0 AND change_b IS NOT DISTINCT FROM 0 AND fee IS NOT DISTINCT FROM 0));
ALTER TABLE duel_hand DROP CONSTRAINT duel_hand_seat_a_key, DROP CONSTRAINT duel_hand_seat_b_key;
CREATE UNIQUE INDEX duel_final_a ON duel_hand(seat_a) WHERE NOT settled OR void_reason IS DISTINCT FROM 'RESTART';
CREATE UNIQUE INDEX duel_final_b ON duel_hand(seat_b) WHERE NOT settled OR void_reason IS DISTINCT FROM 'RESTART';

CREATE FUNCTION bzn_track_hosted_hand() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS(SELECT FROM hosted_room WHERE room_id=NEW.room_id) THEN
        IF TG_OP='INSERT' THEN
            PERFORM bzn_hosted_begin(NEW.room_id,NEW.hand_no,
                ARRAY(SELECT player FROM duel_entry WHERE room_id=NEW.room_id
                    AND entry_id IN (NEW.seat_a,NEW.seat_b) ORDER BY position));
        ELSIF NEW.change_a IS NOT NULL AND OLD.change_a IS NULL THEN
            UPDATE hosted_match SET stage='SETTLING' WHERE room_id=NEW.room_id AND match_no=NEW.hand_no;
            UPDATE hosted_vote SET status='OBSOLETE' WHERE room_id=NEW.room_id AND status='OPEN';
            UPDATE hosted_room SET revision=revision+1 WHERE room_id=NEW.room_id;
        END IF;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER hosted_track_hand AFTER INSERT OR UPDATE OF change_a ON duel_hand
    FOR EACH ROW EXECUTE FUNCTION bzn_track_hosted_hand();

-- Chốt bằng 0 vẫn tăng đúng số ván ở ví. Đợi xác nhận thành công rồi mới mở lượt chơi lại.
ALTER FUNCTION bzn_duel_ack(bigint,uuid,text,bigint) RENAME TO bzn_duel_ack_v15;
CREATE FUNCTION bzn_duel_ack(p_room bigint,p_id uuid,p_phase text,p_value bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE hand duel_hand%ROWTYPE; move_time int;
BEGIN
    IF p_phase<>'SETTLED' OR NOT bzn_hosted_lock(p_room) THEN
        PERFORM bzn_duel_ack_v15(p_room,p_id,p_phase,p_value);
        RETURN;
    END IF;
    SELECT * INTO hand FROM duel_hand WHERE room_id=p_room AND decision_id=p_id AND change_a IS NOT NULL AND NOT settled;
    IF NOT FOUND THEN RETURN; END IF;
    IF hand.void_reason IS NULL THEN
        PERFORM bzn_duel_ack_v15(p_room,p_id,p_phase,p_value);
        PERFORM bzn_hosted_end(p_room,hand.hand_no,'FINISHED');
        RETURN;
    END IF;
    UPDATE duel_hand SET settled=true WHERE decision_id=p_id;
    UPDATE duel_table SET finished=finished+1 WHERE room_id=p_room;
    IF hand.void_reason='RESTART'
       AND EXISTS(SELECT FROM room_module WHERE room_id=p_room AND accepting AND NOT draining)
       AND NOT EXISTS(SELECT FROM duel_entry WHERE room_id=p_room AND phase='PLAYING' AND leave_requested)
       AND (SELECT count(*) FROM hosted_member m JOIN duel_entry e ON m.user_id=e.player AND m.room_id=e.room_id
            WHERE e.room_id=p_room AND e.phase='PLAYING' AND m.role='PLAYER'
            AND m.idle_until>clock_timestamp())=2 THEN
        PERFORM bzn_hosted_end(p_room,hand.hand_no,'RESTARTED');
        UPDATE duel_table SET last_hand=last_hand+1 WHERE room_id=p_room RETURNING move_ms INTO move_time;
        INSERT INTO duel_hand(room_id,hand_no,seat_a,seat_b,expires_ms)
            VALUES(p_room,hand.hand_no+1,hand.seat_a,hand.seat_b,
                   floor(extract(epoch FROM clock_timestamp())*1000)::bigint+move_time);
    ELSE
        UPDATE duel_entry SET phase='RETURNING' WHERE room_id=p_room AND entry_id IN (hand.seat_a,hand.seat_b);
        PERFORM bzn_hosted_end(p_room,hand.hand_no,'STOPPED');
    END IF;
END
$$;

-- Một phiếu mỗi người trong danh sách đã chốt. Phiếu không kéo dài thời gian chơi.
CREATE FUNCTION bzn_hosted_vote(p_room bigint,p_user bigint,p_no bigint,p_act text,p_vote uuid)
RETURNS int LANGUAGE plpgsql AS $$
DECLARE roster bigint[]; v hosted_vote%ROWTYPE; hand duel_hand%ROWTYPE; paid boolean;
BEGIN
    SELECT players INTO roster FROM hosted_match WHERE room_id=p_room AND match_no=p_no AND stage='PLAYING';
    IF NOT FOUND THEN RETURN 12; END IF;
    IF NOT p_user=ANY(roster) THEN RETURN 4; END IF;
    SELECT * INTO hand FROM duel_hand WHERE room_id=p_room AND hand_no=p_no;
    paid := FOUND;
    IF paid AND (hand.change_a IS NOT NULL OR (hand.choice_a IS NOT NULL AND hand.choice_b IS NOT NULL)
       OR hand.expires_ms<=floor(extract(epoch FROM clock_timestamp())*1000)) THEN RETURN 12; END IF;
    SELECT * INTO v FROM hosted_vote WHERE room_id=p_room AND status='OPEN';
    IF p_act IN ('STOP','RESTART') THEN
        IF FOUND THEN RETURN 13; END IF;
        INSERT INTO hosted_vote(room_id,match_no,proposal,approvals,deadline)
            VALUES(p_room,p_no,p_act,ARRAY[p_user],least(clock_timestamp()+interval '30 seconds',
                  to_timestamp(hand.expires_ms/1000.0)));
        RETURN 0;
    END IF;
    IF NOT FOUND OR v.match_no<>p_no OR v.vote_id IS DISTINCT FROM p_vote OR v.deadline<=clock_timestamp()
        OR p_user=ANY(v.approvals) THEN RETURN 13; END IF;
    IF p_act='NO' THEN
        UPDATE hosted_vote SET status='REJECTED',rejected_by=p_user WHERE vote_id=v.vote_id;
        RETURN 0;
    END IF;
    IF p_act<>'YES' THEN RETURN 2; END IF;
    UPDATE hosted_vote SET approvals=array_append(approvals,p_user) WHERE vote_id=v.vote_id RETURNING * INTO v;
    IF NOT v.approvals @> roster THEN RETURN 0; END IF;
    IF v.proposal='RESTART' AND ((SELECT count(*) FROM hosted_member WHERE room_id=p_room AND role='PLAYER'
        AND user_id=ANY(roster) AND idle_until>clock_timestamp())<>cardinality(roster)
        OR NOT EXISTS(SELECT FROM room_module WHERE room_id=p_room AND accepting AND NOT draining)
        OR EXISTS(SELECT FROM duel_entry WHERE room_id=p_room AND phase='PLAYING' AND leave_requested)) THEN
        RETURN 12;
    END IF;
    UPDATE hosted_vote SET status='APPROVED' WHERE vote_id=v.vote_id;
    IF paid THEN
        UPDATE duel_hand SET change_a=0,change_b=0,fee=0,void_reason=v.proposal
          WHERE room_id=p_room AND hand_no=p_no AND NOT settled AND change_a IS NULL;
        IF NOT FOUND THEN RAISE EXCEPTION 'already decided'; END IF;
        UPDATE duel_table SET poll_at=clock_timestamp() WHERE room_id=p_room;
    ELSIF v.proposal='RESTART' THEN
        PERFORM bzn_hosted_end(p_room,p_no,'RESTARTED');
        PERFORM bzn_hosted_begin(p_room,p_no+1,roster);
    ELSE
        PERFORM bzn_hosted_end(p_room,p_no,'STOPPED');
    END IF;
    RETURN 0;
END
$$;

-- Trả mã lỗi giao thức cho Java. Mọi thay đổi của lệnh lỗi được hoàn tác ở biên giao dịch.
CREATE FUNCTION bzn_hosted_act(p_room bigint,p_user bigint,p_action text,p_target bigint,p_role text,
    p_invite uuid,p_hash bytea,p_match bigint,p_vote uuid,p_name text,p_private boolean,p_seat int,p_membership uuid)
RETURNS int LANGUAGE plpgsql AS $$
DECLARE h hosted_room%ROWTYPE; m hosted_member%ROWTYPE; invite hosted_invite%ROWTYPE;
    paid boolean; roster bigint[]; result int; playing boolean; role_to_add text;
BEGIN
    IF NOT bzn_hosted_lock(p_room) THEN RETURN 6; END IF;
    PERFORM bzn_hosted_expire(p_room);
    SELECT * INTO STRICT h FROM hosted_room WHERE room_id=p_room;
    SELECT * INTO m FROM hosted_member WHERE room_id=p_room AND user_id=p_user;
    paid := EXISTS(SELECT FROM duel_table WHERE room_id=p_room);
    -- Phiên khách chỉ được vào phòng chơi vui.
    IF (paid OR h.season<>'') AND p_user>=4611686018427387904 THEN RETURN 4; END IF;
    IF h.season<>'' AND (p_action IN ('INVITE','ACCEPT') OR (p_action='CREATE' AND p_private)) THEN RETURN 4; END IF;
    playing := h.active AND EXISTS(SELECT FROM hosted_match WHERE room_id=p_room
        AND match_no=h.last_match AND p_user=ANY(players));
    IF p_action IN ('CREATE','ENTER','ACCEPT','START','TAKE_SEAT','INVITE') AND NOT EXISTS(
        SELECT FROM room_module x JOIN room_head o USING(room_id) JOIN node_lease l ON l.node_id=o.owner_node
          WHERE x.room_id=p_room AND x.accepting AND NOT x.draining AND l.expires_at>clock_timestamp()
          AND NOT EXISTS(SELECT FROM room_faulted WHERE room_id=p_room)) THEN RETURN 7; END IF;
    IF p_action IN ('CREATE','ENTER','ACCEPT') THEN
        IF m.role IN ('PLAYER','OBSERVER') THEN
            IF p_action='ENTER' THEN RETURN 0; END IF;
            RETURN 13;
        END IF;
        IF p_name IS NULL OR length(p_name) NOT BETWEEN 1 AND 32 THEN RETURN 2; END IF;
        IF p_action='CREATE' THEN
            IF h.host_id IS NOT NULL OR h.active OR EXISTS(SELECT FROM duel_entry WHERE room_id=p_room
                    AND phase NOT IN ('CLOSED','DECLINED')) THEN RETURN 13; END IF;
            DELETE FROM hosted_member WHERE room_id=p_room;
            UPDATE hosted_room SET invite_only=p_private,group_id=uuidv7(),
                chat_floor=coalesce((SELECT max(message_id) FROM chat_message WHERE room_id=p_room),0)
                WHERE room_id=p_room;
            role_to_add := 'PLAYER';
        ELSIF p_action='ACCEPT' THEN
            SELECT * INTO invite FROM hosted_invite WHERE room_id=p_room AND invite_id=p_invite
              AND NOT revoked AND expires_at>clock_timestamp() AND used_by IS NULL;
            IF NOT FOUND OR h.host_id IS NULL OR
                (invite.target_id IS NULL AND (m.role='REMOVED' OR invite.secret_hash IS DISTINCT FROM p_hash))
                OR (invite.target_id IS NOT NULL AND invite.target_id<>p_user) THEN RETURN 4; END IF;
            role_to_add := invite.role;
            UPDATE hosted_invite SET used_by=p_user WHERE invite_id=p_invite;
        ELSE
            IF m.role='REMOVED' OR ((h.host_id IS NULL OR h.invite_only) AND NOT playing) THEN RETURN 4; END IF;
            role_to_add := CASE WHEN playing THEN 'PLAYER' ELSE p_role END;
        END IF;
        IF role_to_add NOT IN ('PLAYER','OBSERVER') OR (playing AND role_to_add<>'PLAYER') THEN RETURN 2; END IF;
        IF (SELECT count(*) FROM hosted_member WHERE room_id=p_room AND role IN ('PLAYER','OBSERVER'))>=256 THEN RETURN 5; END IF;
        INSERT INTO hosted_member(room_id,user_id,nickname,role,idle_until)
            VALUES(p_room,p_user,p_name,role_to_add,clock_timestamp()+make_interval(secs=>h.idle_seconds))
            ON CONFLICT(room_id,user_id) DO UPDATE SET nickname=excluded.nickname,role=excluded.role,
                membership_id=excluded.membership_id,idle_until=excluded.idle_until,ready=false;
        UPDATE hosted_room SET host_id=coalesce(host_id,p_user),revision=revision+1,
            abandon_at=CASE WHEN playing THEN NULL ELSE abandon_at END WHERE room_id=p_room;
        RETURN 0;
    END IF;
    IF m.user_id IS NULL OR m.role NOT IN ('PLAYER','OBSERVER') OR p_membership IS DISTINCT FROM m.membership_id
       THEN RETURN 4; END IF;
    IF p_action IN ('VIEW','HISTORY','STANDINGS') THEN RETURN 0; END IF;
    IF p_action='STAY' THEN
        IF bzn_hosted_touch(p_room,p_user) THEN RETURN 0; END IF;
        RETURN 4;
    END IF;
    IF p_action='EXIT' THEN
        PERFORM bzn_hosted_remove(p_room,p_user,'EXIT');
        RETURN 0;
    END IF;
    IF p_action IN ('INVITE','REVOKE','TRANSFER','KICK','SCHEDULE','UNSCHEDULE','START') AND
       h.host_id IS DISTINCT FROM p_user THEN RETURN 4; END IF;
    IF p_action IN ('START','SCHEDULE','UNSCHEDULE','STOP','RESTART','YES','NO','KICK')
        AND p_match<>h.last_match THEN RETURN 13; END IF;
    IF p_action='INVITE' THEN
        IF p_target<0 OR p_target=p_user OR p_role NOT IN ('PLAYER','OBSERVER') OR p_invite IS NULL
           OR (p_target=0)<>(p_hash IS NOT NULL) THEN RETURN 2; END IF;
        IF (SELECT count(*) FROM hosted_invite WHERE room_id=p_room AND NOT revoked AND used_by IS NULL
            AND expires_at>clock_timestamp())>=128 THEN RETURN 5; END IF;
        INSERT INTO hosted_invite(invite_id,room_id,target_id,role,secret_hash,expires_at)
            VALUES(p_invite,p_room,nullif(p_target,0),p_role,p_hash,clock_timestamp()+interval '15 minutes');
    ELSIF p_action='REVOKE' THEN
        UPDATE hosted_invite SET revoked=true WHERE room_id=p_room AND invite_id=p_invite AND NOT revoked AND used_by IS NULL;
        IF NOT FOUND THEN RETURN 13; END IF;
    ELSIF p_action IN ('TRANSFER','KICK','SCHEDULE','UNSCHEDULE') THEN
        IF p_target<=0 OR p_target=p_user THEN RETURN 2; END IF;
        IF NOT EXISTS(SELECT FROM hosted_member WHERE room_id=p_room AND user_id=p_target
            AND role IN ('PLAYER','OBSERVER')) THEN RETURN 6; END IF;
        IF p_action='TRANSFER' THEN
            UPDATE hosted_room SET host_id=p_target WHERE room_id=p_room;
            UPDATE hosted_invite SET revoked=true WHERE room_id=p_room AND used_by IS NULL AND NOT revoked;
            UPDATE hosted_member SET remove_after=false WHERE room_id=p_room AND user_id=p_target;
        ELSIF p_action='KICK' THEN
            IF h.active THEN RETURN 12; END IF;
            PERFORM bzn_hosted_remove(p_room,p_target,'KICK');
        ELSE
            IF NOT h.active THEN RETURN 12; END IF;
            UPDATE hosted_member SET remove_after=p_action='SCHEDULE' WHERE room_id=p_room AND user_id=p_target;
        END IF;
    ELSIF p_action IN ('TAKE_SEAT','STAND','READY','UNREADY') THEN
        IF m.role<>'PLAYER' OR paid THEN RETURN 4; END IF;
        IF h.active THEN RETURN 12; END IF;
        PERFORM FROM room_seating WHERE room_id=p_room AND p_seat>=0 AND p_seat<capacity FOR UPDATE;
        IF NOT FOUND THEN RETURN 2; END IF;
        IF p_action='TAKE_SEAT' THEN
            IF EXISTS(SELECT FROM lobby_seat WHERE room_id=p_room AND released_ms IS NULL
                      AND (user_id=p_user OR position=p_seat)) THEN RETURN 13; END IF;
            INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms,confirmed)
                VALUES(uuidv7(),p_room,p_seat,p_user,9223372036854775807,true);
        ELSE
            IF NOT EXISTS(SELECT FROM lobby_seat WHERE room_id=p_room AND user_id=p_user
                          AND confirmed AND released_ms IS NULL) THEN RETURN 13; END IF;
            IF p_action='STAND' THEN
                UPDATE lobby_seat SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint
                    WHERE room_id=p_room AND user_id=p_user AND released_ms IS NULL;
            END IF;
        END IF;
        UPDATE hosted_member SET ready=p_action='READY' WHERE room_id=p_room AND user_id=p_user;
    ELSIF p_action='START' THEN
        IF paid OR h.active THEN RETURN 12; END IF;
        SELECT array_agg(s.user_id ORDER BY s.position) INTO roster FROM lobby_seat s
          JOIN hosted_member x ON x.room_id=s.room_id AND x.user_id=s.user_id
          WHERE s.room_id=p_room AND s.released_ms IS NULL AND s.confirmed AND x.role='PLAYER' AND x.ready;
        IF coalesce(cardinality(roster),0)<2 OR cardinality(roster)<>(SELECT count(*) FROM lobby_seat
              WHERE room_id=p_room AND released_ms IS NULL) THEN RETURN 13; END IF;
        PERFORM bzn_hosted_begin(p_room,h.last_match+1,roster);
    ELSIF p_action IN ('STOP','RESTART','YES','NO') THEN
        IF m.role<>'PLAYER' THEN RETURN 4; END IF;
        IF NOT h.active THEN RETURN 12; END IF;
        result := bzn_hosted_vote(p_room,p_user,p_match,p_action,p_vote);
        IF result<>0 THEN RETURN result; END IF;
    ELSE
        RETURN 2;
    END IF;
    IF NOT bzn_hosted_touch(p_room,p_user) AND EXISTS(SELECT FROM hosted_member WHERE room_id=p_room
         AND user_id=p_user AND role IN ('PLAYER','OBSERVER')) THEN RETURN 4; END IF;
    UPDATE hosted_room SET revision=revision+1 WHERE room_id=p_room;
    RETURN 0;
END
$$;

-- Chat đi chung kiểm quyền. Đọc lịch sử và làm mới màn hình không gia hạn hoạt động.
CREATE FUNCTION bzn_hosted_chat(p_room bigint,p_user bigint,p_issued bigint,p_body text,p_member uuid)
RETURNS TABLE(status text,id bigint,audience text) LANGUAGE plpgsql SET lock_timeout='1200ms' AS $$
DECLARE sent record; managed boolean;
BEGIN
    managed:=p_room<>0 AND bzn_hosted_lock(p_room);
    IF managed AND NOT EXISTS(SELECT FROM hosted_member WHERE room_id=p_room AND user_id=p_user
        AND membership_id=p_member AND role='PLAYER' AND idle_until>clock_timestamp()) THEN
        RETURN QUERY SELECT 'DENIED',NULL::bigint,NULL::text; RETURN;
    END IF;
    SELECT * INTO sent FROM bzn_chat_send(p_room,p_user,p_issued,p_body);
    IF managed AND sent.status='OK' THEN
        PERFORM bzn_hosted_touch(p_room,p_user);
        -- Lọc ngay cả khi thông báo hết hạn chưa tới gateway.
        SELECT coalesce(string_agg(membership_id::text,','),'') INTO audience
          FROM hosted_member WHERE room_id=p_room AND role IN ('PLAYER','OBSERVER')
            AND idle_until>clock_timestamp();
    END IF;
    RETURN QUERY SELECT sent.status,sent.id,audience;
END
$$;
