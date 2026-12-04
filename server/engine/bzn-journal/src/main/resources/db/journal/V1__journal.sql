-- Journal của phòng có rào ghi (ADR-0004, ADR-0005; kế hoạch bản 2.1 mục 4.3, 4.7).
-- Quyền ghi nằm ở room_head.owner_epoch và được kiểm BẰNG ngay trong transaction ghi.
-- Thời gian lấy theo đồng hồ của DB; ngày của journal tính theo UTC.

-- Node nào còn sống. Chỉ để điều phối; không phải nguồn quyền ghi.
CREATE TABLE node_lease (
    node_id    text        PRIMARY KEY,
    cell       text        NOT NULL,
    expires_at timestamptz NOT NULL,
    renewed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Quyền ghi và thứ tự của mỗi phòng. owner_epoch chỉ tăng khi đổi chủ, không tăng khi gia hạn lease.
CREATE TABLE room_head (
    room_id     bigint      PRIMARY KEY,
    owner_node  text,
    owner_epoch bigint      NOT NULL DEFAULT 0 CHECK (owner_epoch >= 0),
    last_seq    bigint      NOT NULL DEFAULT 0 CHECK (last_seq >= 0),
    updated_at  timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Sự kiện của phòng, chia phân vùng theo ngày. Khoá chính có khoá phân vùng (day);
-- tính duy nhất và liền mạch của seq do room_head bảo đảm, kể cả qua nửa đêm.
CREATE TABLE room_journal (
    day         date        NOT NULL,
    room_id     bigint      NOT NULL,
    seq         bigint      NOT NULL,
    owner_epoch bigint      NOT NULL,
    kind        smallint    NOT NULL,
    payload     bytea       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (day, room_id, seq)
) PARTITION BY RANGE (day);

CREATE INDEX room_journal_room_seq ON room_journal (room_id, seq);

CREATE TABLE room_snapshot (
    room_id     bigint      NOT NULL,
    seq         bigint      NOT NULL,
    owner_epoch bigint      NOT NULL,
    state       bytea       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (room_id, seq)
);

-- Ngày UTC hiện tại. Biến phiên bzn.today_override chỉ dùng trong test để thử qua nửa đêm.
CREATE FUNCTION bzn_utc_today() RETURNS date
LANGUAGE sql STABLE AS $$
    SELECT coalesce(nullif(current_setting('bzn.today_override', true), '')::date,
                    (now() AT TIME ZONE 'UTC')::date)
$$;

-- Tạo trước phân vùng cho các ngày [p_from, p_from + p_days). Gọi khi khởi động và mỗi ngày.
CREATE FUNCTION bzn_journal_ensure_partitions(p_from date, p_days int) RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    d       date;
    created int := 0;
    name    text;
BEGIN
    FOR i IN 0 .. p_days - 1 LOOP
        d := p_from + i;
        name := 'room_journal_' || to_char(d, 'YYYYMMDD');
        IF to_regclass(name) IS NULL THEN
            EXECUTE format('CREATE TABLE %I PARTITION OF room_journal FOR VALUES FROM (%L) TO (%L)', name, d, d + 1);
            created := created + 1;
        END IF;
    END LOOP;
    RETURN created;
END
$$;

-- Rào: giành quyền ghi phòng nếu thế hệ hiện tại đúng là p_seen_epoch. Tạo room_head nếu phòng mới (epoch 0).
-- Trả thế hệ mới; NULL nghĩa là node khác đã giành trước. Phục hồi (đọc journal) chỉ làm SAU khi rào thành công.
CREATE FUNCTION bzn_room_fence(p_room bigint, p_node text, p_seen_epoch bigint) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    new_epoch bigint;
BEGIN
    INSERT INTO room_head (room_id) VALUES (p_room) ON CONFLICT (room_id) DO NOTHING;
    UPDATE room_head
       SET owner_node = p_node, owner_epoch = owner_epoch + 1, updated_at = clock_timestamp()
     WHERE room_id = p_room AND owner_epoch = p_seen_epoch
    RETURNING owner_epoch INTO new_epoch;
    RETURN new_epoch;
END
$$;

-- Ghi một sự kiện có rào: chỉ thành công khi owner_epoch = p_epoch và last_seq = p_expected_seq.
-- Trả seq mới; NULL nghĩa là đã mất quyền ghi hoặc lệch seq: actor phải dừng ngay.
CREATE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_kind smallint,
                                   p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    new_seq bigint;
BEGIN
    UPDATE room_head
       SET last_seq = last_seq + 1, updated_at = clock_timestamp()
     WHERE room_id = p_room AND owner_epoch = p_epoch AND last_seq = p_expected_seq
    RETURNING last_seq INTO new_seq;
    IF new_seq IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO room_journal (day, room_id, seq, owner_epoch, kind, payload)
    VALUES (bzn_utc_today(), p_room, new_seq, p_epoch, p_kind, p_payload);
    RETURN new_seq;
END
$$;

SELECT bzn_journal_ensure_partitions(bzn_utc_today() - 1, 9);
