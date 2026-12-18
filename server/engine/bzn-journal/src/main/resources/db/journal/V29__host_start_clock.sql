-- Chỉ bật khi tạo nhóm chơi vui có luật HostStart. Phòng cũ và các luật khác giữ hành vi ban đầu.
ALTER TABLE hosted_room
    ADD COLUMN host_start_min int CHECK(host_start_min BETWEEN 2 AND 256),
    ADD COLUMN start_deadline timestamptz,
    ADD CONSTRAINT start_clock_waiting CHECK(start_deadline IS NULL OR
        (host_start_min IS NOT NULL AND host_id IS NOT NULL AND NOT active AND season=''));
CREATE INDEX hosted_start_due ON hosted_room(start_deadline) WHERE start_deadline IS NOT NULL;

-- Mọi thay đổi ghế, sẵn sàng và quyền chủ đều cập nhật phòng dưới cùng khóa.
-- Dùng đúng ghế của START. Giữ nguyên hạn khi xem, mời, đổi khán giả hoặc gửi lại READY.
CREATE FUNCTION bzn_hosted_start_clock() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE total int; willing int;
BEGIN
    IF NEW.active OR NEW.host_id IS NULL OR NEW.host_start_min IS NULL OR NEW.season<>'' THEN
        NEW.start_deadline := NULL;
        RETURN NEW;
    END IF;
    IF NEW.host_id IS DISTINCT FROM OLD.host_id OR NEW.group_id<>OLD.group_id THEN
        NEW.start_deadline := NULL;
    END IF;
    -- Chủ ngồi chơi mặc nhiên sẵn sàng. Nếu chuyển quyền thì ghế cũ vẫn có thể hủy sẵn sàng.
    UPDATE hosted_member m SET ready=true
        WHERE m.room_id=NEW.room_id AND m.user_id=NEW.host_id AND m.role='PLAYER' AND NOT m.ready
          AND EXISTS(SELECT FROM lobby_seat s WHERE s.room_id=m.room_id AND s.user_id=m.user_id
                     AND s.confirmed AND s.released_ms IS NULL);
    SELECT count(*),count(*) FILTER (WHERE s.confirmed AND m.role='PLAYER' AND m.ready
                                     AND m.idle_until>clock_timestamp())
        INTO total,willing FROM lobby_seat s LEFT JOIN hosted_member m USING(room_id,user_id)
        WHERE s.room_id=NEW.room_id AND s.released_ms IS NULL;
    IF total<NEW.host_start_min OR total<>willing THEN
        NEW.start_deadline := NULL;
    ELSIF NEW.start_deadline IS NULL THEN
        NEW.start_deadline := clock_timestamp()+interval '45 seconds';
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER hosted_start_clock BEFORE UPDATE OF revision,active,host_id,group_id,host_start_min
    ON hosted_room FOR EACH ROW
    WHEN (OLD.start_deadline IS NOT NULL OR (NEW.host_start_min IS NOT NULL AND NOT NEW.active))
    EXECUTE FUNCTION bzn_hosted_start_clock();

-- Cả luồng quét và lệnh người dùng (kể cả START) kiểm hạn sau khi khóa, trước khi xét quyền chủ.
ALTER FUNCTION bzn_hosted_expire(bigint) RENAME TO bzn_hosted_expire_v23;
CREATE FUNCTION bzn_hosted_expire(p_room bigint) RETURNS void LANGUAGE plpgsql AS $$
DECLARE prior bigint; successor bigint; successor_name text;
BEGIN
    PERFORM bzn_hosted_expire_v23(p_room);
    SELECT host_id INTO prior FROM hosted_room WHERE room_id=p_room AND NOT active
        AND start_deadline<=clock_timestamp();
    IF NOT FOUND THEN RETURN; END IF;
    SELECT m.user_id,m.nickname INTO successor,successor_name
        FROM hosted_member m JOIN lobby_seat s USING(room_id,user_id)
        WHERE m.room_id=p_room AND m.user_id<>prior AND m.role='PLAYER' AND m.ready
          AND m.idle_until>clock_timestamp() AND s.confirmed AND s.released_ms IS NULL
        ORDER BY random() LIMIT 1;
    IF NOT FOUND THEN
        UPDATE hosted_room SET start_deadline=NULL,revision=revision+1 WHERE room_id=p_room;
        RETURN;
    END IF;
    UPDATE hosted_member SET remove_after=false WHERE room_id=p_room AND user_id=successor;
    UPDATE hosted_invite SET revoked=true WHERE room_id=p_room AND used_by IS NULL AND NOT revoked;
    UPDATE hosted_room SET host_id=successor,revision=revision+1 WHERE room_id=p_room;
    PERFORM bzn_room_notice(p_room,'Hết 45 giây. ' || successor_name || ' là chủ phòng mới.');
END
$$;
