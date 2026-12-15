-- Kênh 0 là sảnh. Quyền ở kênh 0 không truyền xuống các phòng.
CREATE TABLE chat_moderator (
    room_id bigint NOT NULL CHECK(room_id >= 0),
    user_id bigint NOT NULL CHECK(user_id > 0),
    PRIMARY KEY (room_id,user_id)
);
CREATE TABLE chat_mute (
    room_id bigint NOT NULL CHECK(room_id >= 0),
    user_id bigint NOT NULL CHECK(user_id > 0),
    until_at timestamptz NOT NULL,
    PRIMARY KEY (room_id,user_id)
);
CREATE TABLE chat_message (
    message_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room_id bigint NOT NULL CHECK(room_id >= 0),
    user_id bigint NOT NULL CHECK(user_id > 0),
    body text NOT NULL CHECK(length(body) BETWEEN 1 AND 240),
    sent_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX chat_recent ON chat_message(room_id,message_id DESC);
CREATE TABLE chat_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room_id bigint NOT NULL CHECK(room_id >= 0),
    actor_id bigint NOT NULL CHECK(actor_id > 0),
    action text NOT NULL CHECK(action IN ('MUTE','UNMUTE','REMOVE')),
    user_id bigint NOT NULL CHECK(user_id > 0),
    message_id bigint,
    duration_seconds int NOT NULL CHECK(duration_seconds BETWEEN 0 AND 86400),
    reason text NOT NULL CHECK(length(reason) BETWEEN 1 AND 160),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX chat_actions ON chat_audit(room_id,user_id,id DESC);
CREATE TABLE chat_blocked_phrase (
    phrase text PRIMARY KEY CHECK(length(trim(phrase)) BETWEEN 1 AND 240)
);
