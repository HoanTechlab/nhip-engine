-- Chỉ phòng có cấu hình mới cho giữ ghế. Đánh số vị trí từ 0.
CREATE TABLE room_seating (
    room_id bigint PRIMARY KEY REFERENCES room_module(room_id),
    capacity int NOT NULL CHECK(capacity BETWEEN 1 AND 256),
    hold_ms int NOT NULL CHECK(hold_ms BETWEEN 1000 AND 300000)
);

CREATE TABLE lobby_seat (
    reservation_id uuid PRIMARY KEY CHECK(uuid_extract_version(reservation_id) IS NOT DISTINCT FROM 7),
    room_id bigint NOT NULL REFERENCES room_seating(room_id),
    position int NOT NULL CHECK(position BETWEEN 0 AND 255),
    user_id bigint NOT NULL CHECK(user_id>0),
    expires_ms bigint NOT NULL,
    confirmed boolean NOT NULL DEFAULT false,
    released_ms bigint
);
CREATE UNIQUE INDEX lobby_active_position ON lobby_seat(room_id,position) WHERE released_ms IS NULL;
CREATE UNIQUE INDEX lobby_active_user ON lobby_seat(room_id,user_id) WHERE released_ms IS NULL;
