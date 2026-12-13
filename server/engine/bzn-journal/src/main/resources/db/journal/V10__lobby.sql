-- Tách trạng thái tiếp nhận khỏi cấu hình luật bất biến và quyền sở hữu phòng.
ALTER TABLE room_module ADD COLUMN accepting boolean NOT NULL DEFAULT true;
ALTER TABLE room_module ADD COLUMN notice text NOT NULL DEFAULT '' CHECK (length(notice) <= 240);

-- Dùng giờ DB để giới hạn cả khi người chơi gửi đồng thời qua nhiều gateway.
CREATE TABLE lobby_chat_clock (
    user_id bigint PRIMARY KEY CHECK (user_id > 0),
    sent_at timestamptz NOT NULL
);

CREATE OR REPLACE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                             p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    seq bigint;
    enabled boolean;
BEGIN
    IF p_kind IN (1, 13, 15) THEN
        SELECT accepting INTO enabled FROM room_module WHERE room_id = p_room FOR SHARE;
        -- Phòng đời cũ không có dòng module vẫn theo chính sách hiện hữu.
        IF enabled IS FALSE THEN
            RAISE SQLSTATE 'BZ001' USING MESSAGE = 'room paused';
        END IF;
    END IF;
    seq := bzn_journal_append_owned(p_room, p_epoch, p_expected_seq, p_record, p_kind, p_payload);
    IF seq IS NOT NULL AND p_kind IN (1, 13) THEN
        PERFORM bzn_dr_limit_bet();
    END IF;
    RETURN seq;
END
$$;
