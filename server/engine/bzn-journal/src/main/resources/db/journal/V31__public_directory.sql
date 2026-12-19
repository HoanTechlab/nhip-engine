-- Giữ cờ đến khi phát. Phòng có thể mở rồi đóng giữa hai lần quét trong khi khách đã đọc ảnh ở giữa.
ALTER TABLE hosted_room
    ADD COLUMN directory_dirty boolean NOT NULL DEFAULT false,
    ADD COLUMN directory_seats integer NOT NULL DEFAULT 0;

UPDATE hosted_room h SET directory_seats=(SELECT count(*) FROM lobby_seat s
    WHERE s.room_id=h.room_id AND s.confirmed AND s.released_ms IS NULL)
WHERE h.host_id IS NOT NULL AND NOT h.invite_only;

CREATE FUNCTION bzn_hosted_visible_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE was_visible boolean := OLD.host_id IS NOT NULL AND NOT OLD.invite_only;
        visible boolean := NEW.host_id IS NOT NULL AND NOT NEW.invite_only;
BEGIN
    IF NOT visible AND NOT was_visible THEN RETURN NEW; END IF;
    IF visible THEN
        SELECT count(*) INTO NEW.directory_seats FROM lobby_seat
          WHERE room_id=NEW.room_id AND confirmed AND released_ms IS NULL;
    ELSE
        NEW.directory_seats := 0;
    END IF;
    IF was_visible<>visible OR OLD.host_id IS DISTINCT FROM NEW.host_id OR OLD.active<>NEW.active
        OR OLD.group_id<>NEW.group_id OR OLD.directory_seats<>NEW.directory_seats THEN
        NEW.directory_dirty := true;
    END IF;
    RETURN NEW;
END
$$;
-- Sau hosted_start_clock theo thứ tự tên. Thao tác xác nhận phát không kích hoạt lại hàm.
CREATE TRIGGER hosted_visible_change BEFORE UPDATE OF revision,host_id,invite_only,active,group_id ON hosted_room
    FOR EACH ROW EXECUTE FUNCTION bzn_hosted_visible_change();
