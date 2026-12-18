-- Chạy sau room-upgrade lên luật 3, trước OPEN. Không thay đổi chỗ ngồi của phòng đang chạy.
BEGIN;
SET LOCAL lock_timeout='2s';
DO $$
BEGIN
  PERFORM FROM hosted_room WHERE room_id BETWEEN 6100 AND 6115 ORDER BY room_id FOR UPDATE;
  PERFORM FROM room_module WHERE room_id BETWEEN 6100 AND 6115 ORDER BY room_id FOR UPDATE;
  PERFORM FROM room_seating WHERE room_id BETWEEN 6100 AND 6115 ORDER BY room_id FOR UPDATE;
  IF (SELECT count(*) FROM room_module m JOIN hosted_room h USING(room_id) JOIN room_seating s USING(room_id)
       WHERE room_id BETWEEN 6100 AND 6115 AND m.module_id='spy' AND m.rules_version=3
         AND m.draining AND NOT m.accepting AND NOT h.active AND h.host_id IS NULL AND s.capacity IN (8,12)) <> 16
     OR EXISTS (SELECT FROM hosted_member WHERE room_id BETWEEN 6100 AND 6115 AND role<>'LEFT')
     OR EXISTS (SELECT FROM lobby_seat WHERE room_id BETWEEN 6100 AND 6115 AND released_ms IS NULL)
     OR EXISTS (SELECT FROM hosted_match WHERE room_id BETWEEN 6100 AND 6115 AND stage='PLAYING')
     OR EXISTS (SELECT FROM room_faulted WHERE room_id BETWEEN 6100 AND 6115)
  THEN RAISE EXCEPTION 'Cần đủ 16 phòng Gián Điệp phiên bản 3 đã đóng nhận người và trống ghế'; END IF;
  UPDATE room_seating SET capacity=12 WHERE room_id BETWEEN 6100 AND 6115 AND capacity=8;
END $$;
COMMIT;
