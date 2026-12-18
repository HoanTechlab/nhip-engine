-- NULL tắt thông báo. 0 là nhóm mới chưa có thông báo. Không dùng mã của một thành viên làm tác giả.
ALTER TABLE hosted_room ADD COLUMN last_notice_id bigint;
ALTER TABLE chat_message ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE chat_message ADD CONSTRAINT notice_in_room CHECK(user_id IS NOT NULL OR room_id>0);

-- Caller đã khóa phòng. Thông báo dùng cùng thứ tự, ranh giới nhóm và giới hạn 50 dòng của chat.
CREATE FUNCTION bzn_room_notice(p_room bigint,p_text text) RETURNS void LANGUAGE plpgsql AS $$
DECLARE id bigint;
BEGIN
    IF NOT EXISTS(SELECT FROM hosted_room WHERE room_id=p_room AND last_notice_id IS NOT NULL) THEN RETURN; END IF;
    INSERT INTO chat_message(room_id,body) VALUES(p_room,p_text) RETURNING message_id INTO id;
    UPDATE hosted_room SET last_notice_id=id WHERE room_id=p_room;
    DELETE FROM chat_message WHERE message_id IN
        (SELECT message_id FROM chat_message WHERE room_id=p_room ORDER BY message_id DESC OFFSET 50);
END
$$;
REVOKE ALL ON FUNCTION bzn_room_notice(bigint,text) FROM PUBLIC;

CREATE FUNCTION bzn_presence_notice() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE present boolean := NEW.role IN ('PLAYER','OBSERVER');
BEGIN
    IF TG_OP='UPDATE' AND present=(OLD.role IN ('PLAYER','OBSERVER')) THEN RETURN NEW; END IF;
    IF TG_OP='INSERT' AND NOT present THEN RETURN NEW; END IF;
    PERFORM bzn_room_notice(NEW.room_id,NEW.nickname ||
        CASE WHEN present THEN ' đã vào phòng' ELSE ' đã rời phòng' END);
    RETURN NEW;
END
$$;
CREATE TRIGGER hosted_presence_notice AFTER INSERT OR UPDATE OF role ON hosted_member
    FOR EACH ROW EXECUTE FUNCTION bzn_presence_notice();
