-- Danh mục phục vụ sảnh và báo cáo. Mã phí chưa cấu hình có nghĩa là không thu phí.
ALTER TABLE room_module ADD COLUMN fee_code text
    CHECK (fee_code IS NULL OR (game_id > 0 AND fee_code ~ '^[a-z][a-z0-9_-]{0,47}$'));

-- Chỉ lấy thông tin phục vụ thống kê, tách khỏi quyền đọc nội dung và biên nhận riêng.
CREATE TABLE room_event_history (
    event_id text PRIMARY KEY,
    room_id bigint NOT NULL,
    seq bigint NOT NULL CHECK (seq>0),
    occurred_at timestamptz NOT NULL,
    kind smallint NOT NULL,
    cancelled boolean NOT NULL,
    module_id text NOT NULL,
    game_id bigint NOT NULL,
    rules_version int,
    UNIQUE(room_id,seq)
);
CREATE INDEX history_game_day ON room_event_history(module_id, occurred_at);

CREATE TABLE room_report_cursor (
    room_id bigint PRIMARY KEY REFERENCES room_module(room_id),
    last_seq bigint NOT NULL DEFAULT 0,
    advanced_at timestamptz,
    retry_at timestamptz,
    completed_rounds bigint NOT NULL DEFAULT 0,
    cancelled_rounds bigint NOT NULL DEFAULT 0
);
CREATE VIEW game_room_catalog AS
SELECT m.room_id, m.module_id, m.game_id, m.rules_version, m.archetype, m.accepting, m.notice,
       CASE WHEN m.archetype='instant' THEN m.game_id END AS jackpot_id, m.fee_code,
       r.completed_rounds,r.cancelled_rounds
FROM room_module m JOIN room_report_cursor r USING(room_id);
INSERT INTO room_report_cursor(room_id) SELECT room_id FROM room_module;
CREATE FUNCTION bzn_report_register() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO room_report_cursor(room_id) VALUES(NEW.room_id);
    RETURN NEW;
END
$$;
CREATE TRIGGER bzn_register_report AFTER INSERT ON room_module
    FOR EACH ROW EXECUTE FUNCTION bzn_report_register();

-- NULL xử lý lô kế tiếp. Truyền vị trí cụ thể để phát lại mà không thay đổi con trỏ đang chạy.
CREATE FUNCTION bzn_room_history_step(p_room bigint, p_after bigint, p_size integer) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    start_seq bigint;
    stop_seq bigint;
    seen integer;
    added integer;
    identical integer;
    completed integer;
    cancelled_count integer;
BEGIN
    IF p_size IS NULL OR p_size NOT BETWEEN 1 AND 1024 OR p_after < 0 THEN
        RAISE EXCEPTION 'invalid history page';
    END IF;
    SELECT coalesce(p_after,c.last_seq) INTO STRICT start_seq
      FROM room_report_cursor c WHERE c.room_id=p_room FOR UPDATE;
    SELECT last_seq INTO STRICT stop_seq FROM room_head WHERE room_id=p_room;
    IF start_seq > stop_seq THEN RAISE EXCEPTION 'history gap in room %',p_room; END IF;
    IF start_seq=stop_seq THEN RETURN start_seq; END IF;
    stop_seq := start_seq + least(p_size,stop_seq-start_seq);
    WITH batch AS MATERIALIZED (
        SELECT coalesce(j.record_id::text,concat('legacy-',j.room_id,'-',j.seq)) AS event_id,
               j.room_id,j.seq,j.created_at AS occurred_at,j.kind,m.module_id,m.game_id,
               CASE WHEN j.kind=12 AND octet_length(j.payload)>0 THEN get_byte(j.payload,0)=3 ELSE false END AS cancelled,
               coalesce(v.rules_version, (
                   SELECT initial.rules_version FROM room_package_history initial
                    WHERE initial.room_id=j.room_id ORDER BY initial.at_seq LIMIT 1
               ),m.rules_version) AS rules_version
          FROM room_journal j JOIN room_module m USING(room_id)
          LEFT JOIN LATERAL (
              SELECT h.rules_version FROM room_package_history h
               WHERE h.room_id=j.room_id AND h.at_seq<=j.seq
               ORDER BY h.at_seq DESC LIMIT 1
          ) v ON true
         WHERE j.room_id=p_room AND j.seq>start_seq AND j.seq<=stop_seq
    ), written AS (
        INSERT INTO room_event_history(event_id,room_id,seq,occurred_at,kind,module_id,game_id,rules_version,cancelled)
        SELECT event_id,room_id,seq,occurred_at,kind,module_id,game_id,rules_version,cancelled FROM batch
        ON CONFLICT (event_id) DO NOTHING RETURNING event_id
    )
    SELECT (SELECT count(*) FROM batch), (SELECT count(*) FROM written),
           (SELECT count(*) FROM batch b JOIN room_event_history h USING(event_id)
             WHERE (h.room_id,h.seq,h.occurred_at,h.kind,h.module_id,h.game_id,h.rules_version,h.cancelled)
                   IS NOT DISTINCT FROM (b.room_id,b.seq,b.occurred_at,b.kind,b.module_id,b.game_id,b.rules_version,b.cancelled)),
           (SELECT count(*) FROM batch WHERE kind=12 AND NOT cancelled),
           (SELECT count(*) FROM batch WHERE kind=12 AND cancelled)
      INTO seen,added,identical,completed,cancelled_count;
    IF seen<>stop_seq-start_seq THEN RAISE EXCEPTION 'history gap in room %',p_room; END IF;
    IF added+identical<>seen THEN RAISE EXCEPTION 'history conflict in room %',p_room; END IF;
    IF p_after IS NULL THEN
        UPDATE room_report_cursor SET last_seq=stop_seq,advanced_at=clock_timestamp(),retry_at=NULL,
            completed_rounds=completed_rounds+completed,cancelled_rounds=cancelled_rounds+cancelled_count
         WHERE room_id=p_room;
    END IF;
    RETURN stop_seq;
END
$$;
