-- Người đã rời trận không còn giữ phiếu. Trận không tiền chỉ cần người chơi còn hạn trong danh sách chốt đồng ý.
-- Bàn tiền giữ yêu cầu cả hai người vì hạn ván đã tự kết thúc lượt chơi.
CREATE FUNCTION bzn_hosted_voters(p_room bigint,p_roster bigint[],p_paid boolean) RETURNS bigint[]
LANGUAGE sql AS $$
    SELECT CASE WHEN p_paid THEN p_roster ELSE ARRAY(SELECT m.user_id FROM hosted_member m
        WHERE m.room_id=p_room AND m.role='PLAYER' AND m.user_id=ANY(p_roster)
          AND m.idle_until>clock_timestamp() ORDER BY m.user_id) END
$$;

-- Chốt phiếu đang mở khi mọi người có quyền đã đồng ý. Chạy dưới khóa phòng. Không đổi gì nếu chưa đủ phiếu,
-- đã quá hạn hoặc không thể chơi lại.
CREATE FUNCTION bzn_hosted_settle_vote(p_room bigint) RETURNS int LANGUAGE plpgsql AS $$
DECLARE v hosted_vote%ROWTYPE; roster bigint[]; paid boolean; voters bigint[];
BEGIN
    SELECT * INTO v FROM hosted_vote WHERE room_id=p_room AND status='OPEN';
    IF NOT FOUND OR v.deadline<=clock_timestamp() THEN RETURN 0; END IF;
    SELECT players INTO roster FROM hosted_match WHERE room_id=p_room AND match_no=v.match_no AND stage='PLAYING';
    IF NOT FOUND THEN RETURN 12; END IF;
    paid := EXISTS(SELECT FROM duel_hand WHERE room_id=p_room AND hand_no=v.match_no);
    voters := bzn_hosted_voters(p_room,roster,paid);
    IF cardinality(voters)=0 OR NOT v.approvals @> voters THEN RETURN 0; END IF;
    IF v.proposal='RESTART' AND ((SELECT count(*) FROM hosted_member WHERE room_id=p_room AND role='PLAYER'
        AND user_id=ANY(roster) AND idle_until>clock_timestamp())<>cardinality(roster)
        OR NOT EXISTS(SELECT FROM room_module WHERE room_id=p_room AND accepting AND NOT draining)
        OR EXISTS(SELECT FROM duel_entry WHERE room_id=p_room AND phase='PLAYING' AND leave_requested)) THEN
        RETURN 12;
    END IF;
    UPDATE hosted_vote SET status='APPROVED' WHERE vote_id=v.vote_id;
    IF paid THEN
        UPDATE duel_hand SET change_a=0,change_b=0,fee=0,void_reason=v.proposal
          WHERE room_id=p_room AND hand_no=v.match_no AND NOT settled AND change_a IS NULL;
        IF NOT FOUND THEN RAISE EXCEPTION 'already decided'; END IF;
        UPDATE duel_table SET poll_at=clock_timestamp() WHERE room_id=p_room;
    ELSIF v.proposal='RESTART' THEN
        PERFORM bzn_hosted_end(p_room,v.match_no,'RESTARTED');
        PERFORM bzn_hosted_begin(p_room,v.match_no+1,roster);
    ELSE
        PERFORM bzn_hosted_end(p_room,v.match_no,'STOPPED');
    END IF;
    RETURN 0;
END
$$;

-- Một phiếu mỗi người còn thi đấu. Phiếu không kéo dài thời gian chơi.
CREATE OR REPLACE FUNCTION bzn_hosted_vote(p_room bigint,p_user bigint,p_no bigint,p_act text,p_vote uuid)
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
        -- Người duy nhất còn thi đấu quyết định ngay.
        RETURN bzn_hosted_settle_vote(p_room);
    END IF;
    IF NOT FOUND OR v.match_no<>p_no OR v.vote_id IS DISTINCT FROM p_vote OR v.deadline<=clock_timestamp()
        OR p_user=ANY(v.approvals) THEN RETURN 13; END IF;
    IF p_act='NO' THEN
        UPDATE hosted_vote SET status='REJECTED',rejected_by=p_user WHERE vote_id=v.vote_id;
        RETURN 0;
    END IF;
    IF p_act<>'YES' THEN RETURN 2; END IF;
    UPDATE hosted_vote SET approvals=array_append(approvals,p_user) WHERE vote_id=v.vote_id;
    RETURN bzn_hosted_settle_vote(p_room);
END
$$;

-- Người cuối cùng chưa đồng ý rời trận thì phiếu đang mở được chốt ngay, không chờ hết hạn rồi bỏ phiếu lại.
ALTER FUNCTION bzn_hosted_remove(bigint,bigint,text) RENAME TO bzn_hosted_remove_v23;
CREATE FUNCTION bzn_hosted_remove(p_room bigint,p_user bigint,p_reason text) RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    IF NOT bzn_hosted_remove_v23(p_room,p_user,p_reason) THEN RETURN false; END IF;
    PERFORM bzn_hosted_settle_vote(p_room);
    RETURN true;
END
$$;
