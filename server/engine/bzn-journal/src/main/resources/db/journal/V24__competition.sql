-- Một phòng có thể opt-in đội. Số đội, đội hình và hạn lưu được chốt đầu trận.
ALTER TABLE hosted_room ADD COLUMN team_count int NOT NULL DEFAULT 0
    CHECK(team_count=0 OR team_count BETWEEN 2 AND 32);
ALTER TABLE hosted_room ADD COLUMN replay_days int NOT NULL DEFAULT 7 CHECK(replay_days BETWEEN 0 AND 90);
ALTER TABLE hosted_match ADD COLUMN replay_days int NOT NULL DEFAULT 0;
ALTER TABLE hosted_match ADD COLUMN replay_until timestamptz;
ALTER TABLE hosted_match ADD COLUMN replay_id uuid;
CREATE INDEX replay_participants ON hosted_match USING gin(players) WHERE replay_id IS NOT NULL;
CREATE UNIQUE INDEX replay_order ON hosted_match(replay_id) WHERE replay_id IS NOT NULL;
CREATE INDEX hosted_gc ON hosted_match(replay_until) WHERE replay_until IS NOT NULL;

-- Truy cập quản trị. Đổi cấu hình khi phòng trống, không chạm tới các trận cũ.
CREATE FUNCTION bzn_competition_settings(p_room bigint,p_teams int,p_days int) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE hosted_room h SET team_count=p_teams,replay_days=p_days,revision=revision+1
      FROM room_seating s WHERE h.room_id=p_room AND s.room_id=h.room_id AND h.host_id IS NULL AND NOT h.active
        AND p_teams<=s.capacity AND (p_teams=0 OR NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_room));
    IF NOT FOUND THEN RAISE EXCEPTION 'invalid or busy room'; END IF;
END
$$;

CREATE TABLE hosted_team (
    room_id bigint NOT NULL, match_no bigint NOT NULL, user_id bigint NOT NULL,
    team int NOT NULL CHECK(team>0),
    PRIMARY KEY(room_id,match_no,user_id),
    FOREIGN KEY(room_id,match_no) REFERENCES hosted_match
);
CREATE TABLE hosted_team_message (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room_id bigint NOT NULL, match_no bigint NOT NULL, team int NOT NULL, user_id bigint NOT NULL,
    body text NOT NULL CHECK(length(body) BETWEEN 1 AND 240),
    FOREIGN KEY(room_id,match_no,user_id) REFERENCES hosted_team
);
CREATE INDEX hosted_team_recent ON hosted_team_message(room_id,match_no,team,id DESC);

-- Bản phát lại chỉ gồm ảnh công khai, không có lệnh thô, biên nhận, tin nhắn hay trạng thái kín.
CREATE TABLE hosted_frame (
    room_id bigint NOT NULL, match_no bigint NOT NULL,
    frame_no bigint NOT NULL CHECK(frame_no>=0), version bigint NOT NULL,
    elapsed_ms bigint NOT NULL CHECK(elapsed_ms>=0),
    stage text NOT NULL, public_state bytea NOT NULL CHECK(octet_length(public_state)<=16384),
    PRIMARY KEY(room_id,match_no,frame_no),
    FOREIGN KEY(room_id,match_no) REFERENCES hosted_match
);
CREATE FUNCTION bzn_playback_policy() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='INSERT' THEN
        SELECT replay_days INTO NEW.replay_days FROM hosted_room WHERE room_id=NEW.room_id;
    ELSIF NEW.ended_at IS NOT NULL AND OLD.ended_at IS NULL AND NEW.stage='FINISHED' AND NEW.replay_days>0 THEN
        NEW.replay_id:=uuidv7();
        NEW.replay_until:=NEW.ended_at+make_interval(days=>NEW.replay_days);
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER hosted_policy BEFORE INSERT OR UPDATE OF ended_at ON hosted_match
    FOR EACH ROW EXECUTE FUNCTION bzn_playback_policy();

CREATE FUNCTION bzn_public_transition() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE teams int; idx bigint; elapsed bigint;
BEGIN
    IF TG_OP='INSERT' THEN
        SELECT team_count INTO teams FROM hosted_room WHERE room_id=NEW.room_id;
        IF NEW.mode<>'WALLET' AND teams>=2 AND cardinality(NEW.players)>=teams THEN
            INSERT INTO hosted_team(room_id,match_no,user_id,team)
                SELECT NEW.room_id,NEW.match_no,x,1+(pos-1)%teams
                 FROM unnest(NEW.players) WITH ORDINALITY AS participant(x,pos);
        END IF;
    ELSIF NEW.ended_at IS NOT NULL THEN
        DELETE FROM hosted_team_message WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        DELETE FROM hosted_team WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        IF NEW.stage<>'FINISHED' THEN
            DELETE FROM hosted_frame WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
            RETURN NEW;
        END IF;
    END IF;
    IF NEW.replay_days=0 THEN RETURN NEW; END IF;
    IF NEW.mode='WALLET' THEN
        -- Không công bố lựa chọn đối thủ hoặc dữ liệu thanh toán.
        idx:=CASE NEW.stage WHEN 'PLAYING' THEN 0 WHEN 'SETTLING' THEN 1 ELSE 2 END;
    ELSE
        idx:=NEW.version + CASE WHEN NEW.stage='FINISHED' THEN 1 ELSE 0 END;
    END IF;
    IF idx>0 THEN
        SELECT elapsed_ms INTO elapsed FROM hosted_frame
         WHERE room_id=NEW.room_id AND match_no=NEW.match_no AND frame_no=idx-1;
    ELSE
        elapsed:=0;
    END IF;
    IF idx>4096 OR elapsed IS NULL THEN
        -- Không trả bản thiếu đầu hoặc đuôi, cũng không làm hỏng trận khi quá giới hạn.
        UPDATE hosted_match SET replay_days=0,replay_until=NULL,replay_id=NULL
            WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        DELETE FROM hosted_frame WHERE room_id=NEW.room_id AND match_no=NEW.match_no;
        RETURN NEW;
    END IF;
    IF idx>0 THEN
        elapsed:=greatest(elapsed,floor(extract(epoch FROM
            (coalesce(NEW.ended_at,clock_timestamp())-NEW.started_at))*1000)::bigint);
    END IF;
    INSERT INTO hosted_frame VALUES(NEW.room_id,NEW.match_no,idx,NEW.version,elapsed,NEW.stage,NEW.public_state)
        ON CONFLICT(room_id,match_no,frame_no) DO UPDATE SET public_state=excluded.public_state WHERE excluded.frame_no=0;
    RETURN NEW;
END
$$;
CREATE TRIGGER hosted_transition AFTER INSERT OR UPDATE OF public_state,stage ON hosted_match
    FOR EACH ROW EXECUTE FUNCTION bzn_public_transition();

-- Một tài khoản chỉ có một vé tìm trận. Không lấy trình độ từ máy khách.
CREATE TABLE ranked_skill (
    module_id text NOT NULL, rules_version int NOT NULL, season text NOT NULL CHECK(season<>''),
    user_id bigint NOT NULL, rating int NOT NULL DEFAULT 1500, played int NOT NULL DEFAULT 0,
    PRIMARY KEY(module_id,rules_version,season,user_id)
);
CREATE TABLE ranked_ticket (
    user_id bigint PRIMARY KEY CHECK(user_id>0 AND user_id<4611686018427387904),
    ticket_id uuid NOT NULL UNIQUE DEFAULT uuidv7(),
    module_id text NOT NULL, rules_version int NOT NULL, season text NOT NULL,
    nickname text NOT NULL CHECK(length(nickname) BETWEEN 1 AND 32),
    issued_ms bigint NOT NULL, rating int NOT NULL,
    entered_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL DEFAULT clock_timestamp()+interval '120 seconds',
    phase text NOT NULL DEFAULT 'WAITING'
        CHECK(phase IN ('WAITING','OFFERED','CONFIRMED','MATCHED','CANCELLED','EXPIRED','CLOSED')),
    offer_id uuid, assigned_room bigint, match_no bigint
);
CREATE INDEX ranked_waiting ON ranked_ticket(module_id,rules_version,season,rating,entered_at)
    WHERE phase='WAITING';
CREATE INDEX ranked_proposal ON ranked_ticket(offer_id) WHERE offer_id IS NOT NULL;
CREATE TABLE ranked_pair (
    group_id uuid PRIMARY KEY,
    room_id bigint NOT NULL,
    offer_id uuid NOT NULL UNIQUE,
    player_a bigint NOT NULL, player_b bigint NOT NULL CHECK(player_b<>player_a),
    first_match bigint NOT NULL, final_match bigint, delta_a int
);
CREATE INDEX ranked_expiry ON ranked_ticket(expires_at);
CREATE INDEX ranked_active ON hosted_match USING gin(players)
    WHERE mode='RANKED' AND ended_at IS NULL;

-- Một người có thể ở nhiều sảnh, nhưng không thể đánh hai trận xếp hạng cùng lúc.
-- Giữ khóa theo thứ tự cố định cho cả khởi tạo thủ công và cặp do hàng chờ cấp.
CREATE FUNCTION bzn_ranked_admit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE participant bigint; assigned ranked_pair%ROWTYPE;
BEGIN
    SELECT * INTO assigned FROM ranked_pair WHERE group_id=NEW.group_id;
    IF FOUND AND (assigned.final_match IS NOT NULL OR cardinality(NEW.players)<>2
       OR NOT NEW.players @> ARRAY[assigned.player_a,assigned.player_b]) THEN
        RAISE SQLSTATE 'BZ024' USING MESSAGE='ranked pairing is closed or changed';
    END IF;
    FOR participant IN SELECT * FROM unnest(NEW.players) ORDER BY 1 LOOP
        PERFORM pg_advisory_xact_lock(hashtextextended('rank-player:'||participant::text,0));
        IF EXISTS(SELECT FROM hosted_match WHERE mode='RANKED' AND ended_at IS NULL
                  AND players @> ARRAY[participant])
            OR EXISTS(SELECT FROM ranked_ticket WHERE user_id=participant
                  AND phase IN ('WAITING','OFFERED','CONFIRMED') AND expires_at>clock_timestamp()
                  AND (assigned.offer_id IS NULL OR offer_id IS DISTINCT FROM assigned.offer_id)) THEN
            RAISE SQLSTATE 'BZ024' USING MESSAGE='player already in ranked queue or match';
        END IF;
    END LOOP;
    RETURN NEW;
END
$$;
CREATE TRIGGER ranked_admit BEFORE INSERT ON hosted_match FOR EACH ROW
    WHEN (NEW.mode='RANKED') EXECUTE FUNCTION bzn_ranked_admit();

CREATE FUNCTION bzn_search_radius(since_at timestamptz) RETURNS int
LANGUAGE sql STABLE AS $$
    SELECT 100 + 50*least(6,greatest(0,floor(extract(epoch FROM (statement_timestamp()-since_at))/15)::int))
$$;

-- Gọi dưới khóa nhóm ghép và khóa cả hai vé. Xác nhận kép mới cấp phòng và ghế.
CREATE FUNCTION bzn_ranked_open(p_offer uuid) RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE a ranked_ticket%ROWTYPE; b ranked_ticket%ROWTYPE; choice bigint; number bigint; group_key uuid;
BEGIN
    SELECT * INTO a FROM ranked_ticket WHERE offer_id=p_offer AND phase='CONFIRMED' ORDER BY user_id LIMIT 1;
    IF NOT FOUND THEN RETURN NULL; END IF;
    SELECT * INTO b FROM ranked_ticket WHERE offer_id=p_offer AND phase='CONFIRMED' AND user_id<>a.user_id;
    IF NOT FOUND THEN RETURN NULL; END IF;
    IF NOT bzn_lock_player(a.user_id,a.issued_ms) OR NOT bzn_lock_player(b.user_id,b.issued_ms)
       OR least(a.expires_at,b.expires_at)<=clock_timestamp() THEN
        UPDATE ranked_ticket SET phase='EXPIRED' WHERE offer_id=p_offer;
        RETURN NULL;
    END IF;
    SELECT h.room_id INTO choice FROM hosted_room h
      JOIN room_module m USING(room_id) JOIN room_seating s USING(room_id)
      JOIN room_head o USING(room_id) JOIN node_lease l ON l.node_id=o.owner_node
      WHERE (m.module_id,m.rules_version,h.season)=(a.module_id,a.rules_version,a.season)
        AND s.capacity=2 AND h.host_id IS NULL AND NOT h.active AND m.accepting AND NOT m.draining
        AND l.expires_at>clock_timestamp() AND NOT EXISTS(SELECT FROM room_faulted WHERE room_id=h.room_id)
        AND NOT EXISTS(SELECT FROM duel_table WHERE room_id=h.room_id)
        AND NOT EXISTS(SELECT FROM lobby_seat WHERE room_id=h.room_id AND released_ms IS NULL)
      ORDER BY h.room_id LIMIT 1 FOR UPDATE OF h SKIP LOCKED;
    IF NOT FOUND THEN RETURN NULL; END IF;
    IF least(a.expires_at,b.expires_at)<=clock_timestamp() THEN
        UPDATE ranked_ticket SET phase='EXPIRED' WHERE offer_id=p_offer;
        RETURN NULL;
    END IF;
    IF bzn_hosted_act(choice,a.user_id,'CREATE',0,'PLAYER',NULL,NULL,0,NULL,a.nickname,false,0,NULL)<>0 THEN
        RAISE EXCEPTION 'unavailable ranked room';
    END IF;
    IF bzn_hosted_act(choice,b.user_id,'ENTER',0,'PLAYER',NULL,NULL,0,NULL,b.nickname,false,0,NULL)<>0 THEN
        RAISE EXCEPTION 'unavailable ranked seat';
    END IF;
    UPDATE hosted_room SET invite_only=true,host_id=CASE WHEN random()<0.5 THEN a.user_id ELSE b.user_id END
        WHERE room_id=choice RETURNING group_id,last_match+1 INTO group_key,number;
    INSERT INTO lobby_seat(reservation_id,room_id,position,user_id,expires_ms,confirmed)
       VALUES(uuidv7(),choice,0,a.user_id,9223372036854775807,true),
             (uuidv7(),choice,1,b.user_id,9223372036854775807,true);
    INSERT INTO ranked_pair(group_id,room_id,offer_id,player_a,player_b,first_match)
       VALUES(group_key,choice,p_offer,a.user_id,b.user_id,number);
    PERFORM bzn_hosted_begin(choice,number,CASE WHEN random()<0.5 THEN ARRAY[a.user_id,b.user_id]
                                                              ELSE ARRAY[b.user_id,a.user_id] END);
    UPDATE ranked_ticket SET phase='MATCHED',assigned_room=choice,match_no=number WHERE offer_id=p_offer;
    RETURN choice;
END
$$;

CREATE FUNCTION bzn_queue(p_ref bigint,p_user bigint,p_issued bigint,p_action text,p_name text,
    p_ticket uuid,p_offer uuid) RETURNS int LANGUAGE plpgsql AS $$
DECLARE mod_id text; ver int; season_id text; self ranked_ticket%ROWTYPE;
    peer bigint; token uuid; live_match bigint;
BEGIN
    IF p_user<=0 OR p_user>=4611686018427387904 THEN RETURN 4; END IF;
    SELECT m.module_id,m.rules_version,h.season INTO mod_id,ver,season_id
        FROM hosted_room h JOIN room_module m USING(room_id) JOIN room_seating s USING(room_id)
        WHERE h.room_id=p_ref AND h.season<>'' AND s.capacity=2
        AND NOT EXISTS(SELECT FROM duel_table WHERE room_id=p_ref);
    IF NOT FOUND THEN RETURN 4; END IF;
    -- Khóa độc lập theo trò, phiên bản và mùa. Không giữ trong lúc đợi người chơi phản hồi.
    PERFORM pg_advisory_xact_lock(hashtextextended('ranked:'||mod_id||':'||ver||':'||season_id,0));
    -- Hai yêu cầu đầu ở hai mùa khác nhau có thể cùng gặp lúc chưa có vé.
    PERFORM pg_advisory_xact_lock(hashtextextended('rank-ticket:'||p_user::text,0));
    SELECT * INTO self FROM ranked_ticket WHERE user_id=p_user FOR UPDATE;
    IF p_action NOT IN ('FIND','POLL','ACCEPT','CANCEL') THEN RETURN 2; END IF;
    IF p_action<>'FIND' AND (self.ticket_id IS NULL OR p_ticket IS DISTINCT FROM self.ticket_id) THEN RETURN 13; END IF;
    IF self.phase='MATCHED' THEN
        SELECT h.last_match INTO live_match FROM ranked_pair a JOIN hosted_room h USING(room_id,group_id)
         WHERE a.offer_id=self.offer_id AND h.active AND a.final_match IS NULL;
        IF live_match IS NULL THEN
            UPDATE ranked_ticket SET phase='CLOSED' WHERE user_id=p_user;
            self.phase:='CLOSED';
        ELSIF live_match<>self.match_no THEN
            UPDATE ranked_ticket SET match_no=live_match WHERE user_id=p_user;
        END IF;
    END IF;
    IF self.phase IN ('WAITING','OFFERED','CONFIRMED') AND self.expires_at<=clock_timestamp() THEN
        UPDATE ranked_ticket SET phase='EXPIRED' WHERE user_id=p_user;
        self.phase:='EXPIRED';
    END IF;
    IF p_action='FIND' AND (self.user_id IS NULL OR self.phase IN ('EXPIRED','CANCELLED','CLOSED')) THEN
        IF p_name IS NULL OR length(p_name) NOT BETWEEN 1 AND 32 THEN RETURN 2; END IF;
        PERFORM pg_advisory_xact_lock(hashtextextended('rank-player:'||p_user::text,0));
        IF EXISTS(SELECT FROM hosted_match WHERE mode='RANKED' AND ended_at IS NULL
                   AND players @> ARRAY[p_user]) THEN RETURN 13; END IF;
        INSERT INTO ranked_skill(module_id,rules_version,season,user_id)
            VALUES(mod_id,ver,season_id,p_user) ON CONFLICT DO NOTHING;
        DELETE FROM ranked_ticket WHERE user_id=p_user;
        INSERT INTO ranked_ticket(user_id,module_id,rules_version,season,nickname,issued_ms,rating)
            SELECT p_user,mod_id,ver,season_id,p_name,p_issued,rating FROM ranked_skill
              WHERE (module_id,rules_version,season,user_id)=(mod_id,ver,season_id,p_user)
            RETURNING * INTO self;
    END IF;
    IF (self.module_id,self.rules_version,self.season) IS DISTINCT FROM (mod_id,ver,season_id) THEN RETURN 13; END IF;
    IF self.phase IN ('EXPIRED','CANCELLED','CLOSED') THEN RETURN 0; END IF;
    IF self.phase='MATCHED' THEN
        IF p_action='CANCEL' THEN RETURN 12; END IF;
        IF p_action='ACCEPT' AND p_offer IS DISTINCT FROM self.offer_id THEN RETURN 13; END IF;
        RETURN 0;
    END IF;
    IF p_action='CANCEL' THEN
        UPDATE ranked_ticket SET phase='CANCELLED'
            WHERE user_id=p_user OR (offer_id=self.offer_id AND phase IN ('OFFERED','CONFIRMED'));
        RETURN 0;
    END IF;
    IF p_action='ACCEPT' THEN
        IF self.phase NOT IN ('OFFERED','CONFIRMED') OR p_offer IS DISTINCT FROM self.offer_id THEN RETURN 13; END IF;
        UPDATE ranked_ticket SET phase='CONFIRMED',issued_ms=p_issued WHERE user_id=p_user;
        self.phase:='CONFIRMED';
    END IF;
    IF self.phase='CONFIRMED' THEN
        PERFORM bzn_ranked_open(self.offer_id);
        RETURN 0;
    END IF;
    IF self.phase<>'WAITING' THEN RETURN 0; END IF;
    SELECT t.user_id INTO peer FROM ranked_ticket t
      WHERE (t.module_id,t.rules_version,t.season)=(mod_id,ver,season_id) AND t.user_id<>p_user
        AND t.phase='WAITING' AND t.expires_at>clock_timestamp()
        AND t.rating BETWEEN self.rating-bzn_search_radius(self.entered_at) AND self.rating+bzn_search_radius(self.entered_at)
        AND abs(t.rating-self.rating)<=bzn_search_radius(t.entered_at)
        AND bzn_player_allowed(t.user_id,t.issued_ms)
      ORDER BY abs(t.rating-self.rating),t.entered_at,t.user_id LIMIT 1 FOR UPDATE SKIP LOCKED;
    IF FOUND THEN
        token:=uuidv7();
        UPDATE ranked_ticket SET phase='OFFERED',offer_id=token,expires_at=clock_timestamp()+interval '20 seconds'
            WHERE user_id IN (p_user,peer);
    END IF;
    RETURN 0;
END
$$;

-- Elo riêng cho trận do hàng chờ ghép, hệ số K=32. Mỗi cặp chỉ ghi một kết quả.
CREATE FUNCTION bzn_apply_rating(p_room bigint,p_no bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE game hosted_match%ROWTYPE; pair ranked_pair%ROWTYPE; ra int; rb int; pa int; pb int;
    delta int; actual numeric;
BEGIN
    SELECT * INTO game FROM hosted_match WHERE room_id=p_room AND match_no=p_no
         AND stage='FINISHED' AND mode='RANKED';
    IF NOT FOUND THEN RETURN; END IF;
    SELECT * INTO pair FROM ranked_pair WHERE group_id=game.group_id AND final_match IS NULL FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;
    SELECT points INTO STRICT pa FROM hosted_score WHERE room_id=p_room AND match_no=p_no AND user_id=pair.player_a;
    SELECT points INTO STRICT pb FROM hosted_score WHERE room_id=p_room AND match_no=p_no AND user_id=pair.player_b;
    SELECT rating INTO STRICT ra FROM ranked_skill WHERE (module_id,rules_version,season,user_id)=
        (game.module_id,game.rules_version,game.season,pair.player_a) FOR UPDATE;
    SELECT rating INTO STRICT rb FROM ranked_skill WHERE (module_id,rules_version,season,user_id)=
        (game.module_id,game.rules_version,game.season,pair.player_b) FOR UPDATE;
    actual:=CASE WHEN pa>pb THEN 1 WHEN pa<pb THEN 0 ELSE 0.5 END;
    delta:=round(32*(actual-1/(1+power(10::numeric,(rb-ra)/400.0))))::int;
    UPDATE ranked_skill SET played=played+1,rating=rating+CASE WHEN user_id=pair.player_a THEN delta ELSE -delta END
        WHERE (module_id,rules_version,season)=(game.module_id,game.rules_version,game.season)
        AND user_id IN (pair.player_a,pair.player_b);
    UPDATE ranked_pair SET final_match=p_no,delta_a=delta WHERE group_id=game.group_id;
END
$$;
CREATE FUNCTION bzn_close_pair() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE ranked_pair SET final_match=NEW.match_no
       WHERE group_id=NEW.group_id AND final_match IS NULL;
    RETURN NEW;
END
$$;
CREATE TRIGGER ranked_aborted AFTER UPDATE OF stage ON hosted_match FOR EACH ROW
    WHEN (NEW.mode='RANKED' AND NEW.stage IN ('STOPPED','ABANDONED'))
    EXECUTE FUNCTION bzn_close_pair();

-- Dọn tối đa 128 trận và 4.097 khung trong một giao dịch. Trả true nếu còn việc.
CREATE FUNCTION bzn_prune_playback() RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE tickets int;
BEGIN
    WITH pending AS (
        SELECT room_id,match_no,replay_until,CASE WHEN mode='WALLET' THEN 3 ELSE version+2 END AS frames
        FROM hosted_match WHERE replay_until<=statement_timestamp()
        ORDER BY replay_until,room_id,match_no LIMIT 128 FOR UPDATE SKIP LOCKED
    ), expired AS (
        SELECT room_id,match_no,sum(frames) OVER (ORDER BY replay_until,room_id,match_no) AS running
        FROM pending
    ), closed AS (
        UPDATE hosted_match m SET replay_until=NULL,replay_id=NULL FROM expired e
        WHERE m.room_id=e.room_id AND m.match_no=e.match_no AND e.running<=4097 RETURNING m.room_id,m.match_no
    )
    DELETE FROM hosted_frame f USING closed x WHERE f.room_id=x.room_id AND f.match_no=x.match_no;
    -- Giữ một ngày để nhận lại yêu cầu trễ. Không xóa vé của trận đang diễn ra.
    WITH stale AS (
        SELECT t.user_id FROM ranked_ticket t
        WHERE expires_at < statement_timestamp()-interval '1 day' AND
            (phase<>'MATCHED' OR EXISTS (SELECT FROM ranked_pair p
                WHERE p.offer_id=t.offer_id AND p.final_match IS NOT NULL))
        ORDER BY expires_at LIMIT 512 FOR UPDATE SKIP LOCKED
    )
    DELETE FROM ranked_ticket t USING stale x WHERE t.user_id=x.user_id;
    GET DIAGNOSTICS tickets=ROW_COUNT;
    RETURN tickets=512 OR EXISTS(SELECT FROM hosted_match WHERE replay_until<=statement_timestamp());
END
$$;

-- Chỉ dịch vụ phòng với vai trò sở hữu kho được phép gọi trực tiếp các thao tác nội bộ này.
REVOKE ALL ON FUNCTION bzn_competition_settings(bigint,int,int),bzn_ranked_open(uuid),bzn_apply_rating(bigint,bigint),bzn_prune_playback(),
    bzn_queue(bigint,bigint,bigint,text,text,uuid,uuid) FROM PUBLIC;
