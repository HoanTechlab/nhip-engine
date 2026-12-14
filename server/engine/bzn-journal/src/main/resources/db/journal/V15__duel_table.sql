-- Bàn hai chỗ, mỗi lần mua chỗ chơi đúng một ván. Thay đổi tiền qua dịch vụ ví sau commit.
CREATE TABLE duel_table (
    room_id bigint PRIMARY KEY REFERENCES room_seating(room_id),
    currency smallint NOT NULL CHECK(currency IN (1,2)),
    buy_in bigint NOT NULL CHECK(buy_in>0 AND buy_in<=4611686018427387903),
    stake bigint NOT NULL CHECK(stake BETWEEN 1 AND buy_in),
    fee bigint NOT NULL CHECK(fee>=0 AND fee<stake),
    move_ms int NOT NULL CHECK(move_ms BETWEEN 1000 AND 300000),
    wait_ms int NOT NULL DEFAULT 60000 CHECK(wait_ms BETWEEN 1000 AND 300000),
    last_hand bigint NOT NULL DEFAULT 0,
    finished bigint NOT NULL DEFAULT 0 CHECK(finished BETWEEN 0 AND last_hand),
    poll_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE duel_entry (
    entry_id uuid PRIMARY KEY DEFAULT uuidv7(),
    reservation_id uuid UNIQUE NOT NULL REFERENCES lobby_seat(reservation_id),
    room_id bigint NOT NULL REFERENCES duel_table(room_id),
    player bigint NOT NULL CHECK(player>0),
    position int NOT NULL CHECK(position IN (0,1)),
    currency smallint NOT NULL,
    buy_in bigint NOT NULL,
    stake bigint NOT NULL,
    fee bigint NOT NULL,
    phase text NOT NULL CHECK(phase IN ('FUNDING','READY','PLAYING','RETURNING','CLOSED','DECLINED')),
    leave_requested boolean NOT NULL DEFAULT false,
    ready_until bigint,
    refund_id uuid NOT NULL DEFAULT uuidv7() UNIQUE,
    returned bigint,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE UNIQUE INDEX duel_position_active ON duel_entry(room_id,position) WHERE phase NOT IN ('CLOSED','DECLINED');
CREATE UNIQUE INDEX duel_player_active ON duel_entry(room_id,player) WHERE phase NOT IN ('CLOSED','DECLINED');
CREATE INDEX duel_player_history ON duel_entry(room_id,player,created_at DESC);
CREATE TABLE duel_hand (
    room_id bigint NOT NULL REFERENCES duel_table(room_id),
    hand_no bigint NOT NULL,
    decision_id uuid NOT NULL UNIQUE DEFAULT uuidv7(),
    seat_a uuid NOT NULL UNIQUE REFERENCES duel_entry(entry_id),
    seat_b uuid NOT NULL UNIQUE REFERENCES duel_entry(entry_id),
    expires_ms bigint NOT NULL,
    choice_a smallint CHECK(choice_a BETWEEN 1 AND 3),
    choice_b smallint CHECK(choice_b BETWEEN 1 AND 3),
    change_a bigint,
    change_b bigint,
    fee bigint,
    settled boolean NOT NULL DEFAULT false,
    PRIMARY KEY(room_id,hand_no),
    CHECK(seat_a<>seat_b),
    CHECK((change_a IS NULL)=(change_b IS NULL) AND (change_a IS NULL)=(fee IS NULL)),
    CHECK(change_a+change_b+fee=0),
    CHECK(NOT settled OR change_a IS NOT NULL)
);
CREATE UNIQUE INDEX duel_one_open_hand ON duel_hand(room_id) WHERE NOT settled;
CREATE TABLE duel_action (
    action_id uuid PRIMARY KEY CHECK(uuid_extract_version(action_id) IS NOT DISTINCT FROM 7),
    room_id bigint NOT NULL REFERENCES duel_table(room_id),
    player bigint NOT NULL,
    request bytea NOT NULL
);

-- 0 thành công. Mã lỗi còn lại theo giao thức. Khóa bàn trước rồi tới hàng chính sách ghế.
CREATE FUNCTION bzn_duel_act(p_room bigint,p_user bigint,p_action uuid,p_op int,p_token uuid,p_hand bigint,
    p_choice int,p_currency int,p_buy bigint,p_stake bigint,p_fee bigint,p_body bytea)
RETURNS int LANGUAGE plpgsql AS $$
DECLARE
    cfg duel_table%ROWTYPE;
    seat lobby_seat%ROWTYPE;
    entry duel_entry%ROWTYPE;
    previous duel_action%ROWTYPE;
    now_ms bigint;
BEGIN
    SELECT * INTO cfg FROM duel_table WHERE room_id=p_room FOR UPDATE;
    IF NOT FOUND THEN RETURN 6; END IF;
    SELECT * INTO previous FROM duel_action WHERE action_id=p_action;
    IF FOUND THEN
        IF previous.room_id=p_room AND previous.player=p_user AND previous.request=p_body THEN RETURN 0; END IF;
        RETURN 21;
    END IF;
    PERFORM FROM room_seating WHERE room_id=p_room AND capacity=2 FOR UPDATE;
    IF NOT FOUND THEN RETURN 7; END IF;
    now_ms := floor(extract(epoch FROM clock_timestamp())*1000)::bigint;
    IF p_op=2 THEN
        IF (cfg.currency,cfg.buy_in,cfg.stake,cfg.fee) IS DISTINCT FROM (p_currency,p_buy,p_stake,p_fee)
          THEN RETURN 13; END IF;
        PERFORM FROM room_module m JOIN room_head h USING(room_id) JOIN node_lease l ON l.node_id=h.owner_node
          WHERE m.room_id=p_room AND m.accepting AND l.expires_at>clock_timestamp()
            AND NOT EXISTS (SELECT FROM room_faulted f WHERE f.room_id=p_room)
            AND bzn_dr_admission_state() IN ('open','disabled') FOR SHARE OF m,h;
        IF NOT FOUND THEN RETURN 7; END IF;
        SELECT * INTO seat FROM lobby_seat WHERE reservation_id=p_token AND user_id=p_user AND room_id=p_room
          AND released_ms IS NULL AND NOT confirmed AND expires_ms>now_ms;
        IF NOT FOUND THEN RETURN 13; END IF;
        UPDATE lobby_seat SET confirmed=true WHERE reservation_id=p_token;
        INSERT INTO duel_entry(reservation_id,room_id,player,position,currency,buy_in,stake,fee,phase)
          VALUES(p_token,p_room,p_user,seat.position,cfg.currency,cfg.buy_in,cfg.stake,cfg.fee,'FUNDING');
    ELSE
        SELECT * INTO entry FROM duel_entry WHERE room_id=p_room AND player=p_user AND reservation_id=p_token
          AND phase NOT IN ('CLOSED','DECLINED');
        IF NOT FOUND THEN RETURN 13; END IF;
        IF p_op=3 THEN
            IF p_choice NOT BETWEEN 1 AND 3 OR p_hand<>cfg.last_hand OR entry.phase<>'PLAYING' THEN RETURN 12; END IF;
            UPDATE duel_hand SET choice_a=CASE WHEN seat_a=entry.entry_id THEN p_choice ELSE choice_a END,
                choice_b=CASE WHEN seat_b=entry.entry_id THEN p_choice ELSE choice_b END
             WHERE room_id=p_room AND hand_no=p_hand AND NOT settled AND change_a IS NULL AND expires_ms>now_ms
               AND ((seat_a=entry.entry_id AND choice_a IS NULL) OR (seat_b=entry.entry_id AND choice_b IS NULL));
            IF NOT FOUND THEN RETURN 12; END IF;
        ELSIF p_op=4 THEN
            UPDATE duel_entry SET leave_requested=true WHERE entry_id=entry.entry_id;
        ELSE
            RETURN 2;
        END IF;
    END IF;
    INSERT INTO duel_action(action_id,room_id,player,request) VALUES(p_action,p_room,p_user,p_body);
    UPDATE duel_table SET poll_at=clock_timestamp() WHERE room_id=p_room;
    RETURN 0;
END
$$;

-- Phục hồi từ trạng thái bền sau bất kỳ lần ngắt nào. Không giữ kết nối ví trong giao dịch này.
CREATE FUNCTION bzn_duel_tick(p_room bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    cfg duel_table%ROWTYPE;
    a duel_entry%ROWTYPE;
    b duel_entry%ROWTYPE;
    moment bigint;
BEGIN
    SELECT * INTO STRICT cfg FROM duel_table WHERE room_id=p_room FOR UPDATE;
    moment := floor(extract(epoch FROM clock_timestamp())*1000)::bigint;
    UPDATE duel_table SET poll_at=clock_timestamp()+interval '250 milliseconds' WHERE room_id=p_room;
    UPDATE duel_entry SET phase='RETURNING' WHERE room_id=p_room AND phase='READY'
      AND (leave_requested OR ready_until<=moment OR (currency,buy_in,stake,fee) IS DISTINCT FROM
        (cfg.currency,cfg.buy_in,cfg.stake,cfg.fee) OR bzn_dr_admission_state() NOT IN ('open','disabled')
        OR NOT EXISTS (SELECT FROM room_module m JOIN room_head h USING(room_id)
           JOIN node_lease l ON l.node_id=h.owner_node WHERE m.room_id=p_room AND m.accepting
           AND l.expires_at>clock_timestamp() AND NOT EXISTS (SELECT FROM room_faulted f WHERE f.room_id=p_room)));
    IF EXISTS (SELECT FROM duel_hand WHERE room_id=p_room AND NOT settled) THEN RETURN; END IF;
    SELECT * INTO a FROM duel_entry WHERE room_id=p_room AND phase='READY' AND position=0;
    SELECT * INTO b FROM duel_entry WHERE room_id=p_room AND phase='READY' AND position=1;
    IF a.entry_id IS NULL OR b.entry_id IS NULL THEN RETURN; END IF;
    INSERT INTO duel_hand(room_id,hand_no,seat_a,seat_b,expires_ms)
      VALUES(p_room,cfg.last_hand+1,a.entry_id,b.entry_id,moment+cfg.move_ms);
    UPDATE duel_table SET last_hand=last_hand+1 WHERE room_id=p_room;
    UPDATE duel_entry SET phase='PLAYING' WHERE entry_id IN (a.entry_id,b.entry_id);
END
$$;

CREATE FUNCTION bzn_duel_ack(p_room bigint,p_id uuid,p_phase text,p_value bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    cfg duel_table%ROWTYPE;
    token uuid;
BEGIN
    SELECT * INTO STRICT cfg FROM duel_table WHERE room_id=p_room FOR UPDATE;
    IF p_phase='SETTLED' THEN
        UPDATE duel_hand SET settled=true WHERE decision_id=p_id AND room_id=p_room AND change_a IS NOT NULL AND NOT settled;
        IF FOUND THEN
            UPDATE duel_table SET finished=finished+1 WHERE room_id=p_room;
            UPDATE duel_entry e SET phase='RETURNING' FROM duel_hand h WHERE h.decision_id=p_id
              AND e.entry_id IN (h.seat_a,h.seat_b) AND e.phase='PLAYING';
        END IF;
    ELSIF p_phase='FUNDED' THEN
        UPDATE duel_entry SET phase='READY',ready_until=floor(extract(epoch FROM clock_timestamp())*1000)::bigint+cfg.wait_ms
          WHERE room_id=p_room AND entry_id=p_id AND phase='FUNDING' AND buy_in=p_value;
    ELSIF p_phase IN ('RETURNED','DECLINED') THEN
        UPDATE duel_entry SET phase=CASE WHEN p_phase='RETURNED' THEN 'CLOSED' ELSE 'DECLINED' END,
           returned=p_value WHERE room_id=p_room AND
             ((p_phase='RETURNED' AND refund_id=p_id AND phase='RETURNING') OR
              (p_phase='DECLINED' AND entry_id=p_id AND phase='FUNDING'))
        RETURNING reservation_id INTO token;
        IF FOUND THEN
            UPDATE lobby_seat SET released_ms=floor(extract(epoch FROM clock_timestamp())*1000)::bigint
             WHERE reservation_id=token AND released_ms IS NULL;
        END IF;
    END IF;
END
$$;
