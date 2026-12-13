-- Chỉ mục biên nhận cùng mốc sao lưu với ảnh và journal của phòng.
CREATE TABLE room_receipt (
    room_id     bigint NOT NULL REFERENCES room_head(room_id),
    action_id   uuid NOT NULL,
    user_id     bigint NOT NULL CHECK (user_id > 0),
    transfer_id uuid,
    kind        smallint NOT NULL CHECK (kind IN (1,13,15)),
    intent_seq  bigint NOT NULL CHECK (intent_seq > 0),
    input_hash  bytea NOT NULL CHECK (octet_length(input_hash) = 32),
    reply       bytea NOT NULL,
    CHECK ((kind = 15) = (transfer_id IS NULL)),
    PRIMARY KEY (room_id, action_id),
    UNIQUE (room_id, transfer_id)
);

CREATE INDEX room_receipt_player ON room_receipt (user_id, room_id, intent_seq DESC);
