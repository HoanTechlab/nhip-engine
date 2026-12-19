-- Mỗi người chơi dùng chung một hộp thư cho mọi game và thiết bị.
CREATE TABLE player_notification (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES identity_account(user_id),
    event_key text NOT NULL CHECK (length(event_key) BETWEEN 1 AND 128),
    kind text NOT NULL,
    room_id bigint NOT NULL DEFAULT 0,
    created_ms bigint NOT NULL,
    expires_ms bigint NOT NULL,
    is_read boolean NOT NULL DEFAULT false,
    claimed boolean NOT NULL DEFAULT false,
    UNIQUE (user_id, event_key)
);
CREATE INDEX notification_page ON player_notification(user_id, id DESC);
CREATE INDEX notification_unread ON player_notification(user_id) WHERE NOT is_read;
CREATE INDEX notification_age ON player_notification(created_ms);

CREATE TABLE notification_options (
    user_id bigint PRIMARY KEY REFERENCES identity_account(user_id),
    sound boolean NOT NULL DEFAULT true,
    vibration boolean NOT NULL DEFAULT true,
    quiet boolean NOT NULL DEFAULT false
);

-- Gộp nhiều thay đổi cùng lúc. Ghi cùng giao dịch với hộp thư.
CREATE TABLE notification_outbox (
    user_id bigint PRIMARY KEY REFERENCES identity_account(user_id),
    alert_id bigint NOT NULL DEFAULT 0,
    queued_at timestamptz NOT NULL DEFAULT now()
);

-- Nhắc lượt ngắn hạn không xuất hiện trong hộp thư.
CREATE TABLE notification_turn (
    user_id bigint NOT NULL REFERENCES identity_account(user_id),
    turn_key text NOT NULL,
    created_ms bigint NOT NULL,
    PRIMARY KEY(user_id, turn_key)
);
CREATE INDEX notification_turn_age ON notification_turn(created_ms);
