-- Chốt cùng định danh luật và tài khoản trên mọi tiến trình nhận lại phòng.
CREATE TABLE room_module (
    room_id bigint PRIMARY KEY REFERENCES room_head(room_id),
    module_id text NOT NULL,
    rules_version integer NOT NULL CHECK (rules_version > 0),
    archetype text NOT NULL CHECK (archetype IN ('manual', 'round', 'instant', 'state')),
    game_id bigint NOT NULL CHECK (game_id >= 0),
    betting_ms bigint NOT NULL CHECK (betting_ms >= 0)
);
