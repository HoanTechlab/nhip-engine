-- Schema ví (ADR-0007, ADR-0008, ADR-0009; kế hoạch bản 2.1 mục 5.1–5.3).
-- Một CSDL vật lý cho P1–P2, 1.024 phân vùng logic, mỗi phân vùng một chủ ghi có rào.
-- Mọi mã chống trùng là UUIDv7; các bảng theo mã được phân vùng RANGE theo chính mã đó (theo tháng),
-- nên khoá duy nhất theo mã hợp lệ trên bảng cha và lệnh gửi lại sang tháng sau vẫn bị nhận ra là trùng.

-- Rào cho chủ phân vùng: mỗi transaction (hoặc lô gom commit) kiểm owner_epoch = :e.
CREATE TABLE partition_head (
    partition_id int         PRIMARY KEY CHECK (partition_id BETWEEN 0 AND 1023),
    owner_node   text,
    owner_epoch  bigint      NOT NULL DEFAULT 0 CHECK (owner_epoch >= 0),
    updated_at   timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO partition_head (partition_id) SELECT g FROM generate_series(0, 1023) AS g;

-- kind: 1 người chơi, 2 nhà cái, 3 hũ, 4 phí, 5 khuyến mãi, 6 bên ngoài.
-- Tài khoản người chơi lưu sẵn số dư (available, held, version). Tài khoản cộng dồn (aggregate) không cập nhật
-- theo từng chuyển khoản: số dư = base + tổng bút toán đã áp dụng (mục 5.1).
CREATE TABLE account (
    account_id     uuid        PRIMARY KEY,
    kind           smallint    NOT NULL CHECK (kind BETWEEN 1 AND 6),
    owner_ref      text        NOT NULL,
    currency       smallint    NOT NULL,
    partition_id   int         NOT NULL CHECK (partition_id BETWEEN 0 AND 1023),
    aggregate      boolean     NOT NULL,
    allow_negative boolean     NOT NULL DEFAULT false,
    available      bigint      NOT NULL DEFAULT 0,
    held           bigint      NOT NULL DEFAULT 0 CHECK (held >= 0),
    version        bigint      NOT NULL DEFAULT 0,
    epoch          bigint      NOT NULL DEFAULT 1,
    created_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (kind, owner_ref, currency),
    CHECK (allow_negative OR available >= 0),
    CHECK ((kind = 1) <> aggregate),
    CHECK (kind <> 1 OR NOT allow_negative)
);

-- Sổ chống trùng và trạng thái của mỗi chuyển khoản.
-- state: 1 PENDING (đang giữ), 2 POSTED, 3 VOIDED, 4 REJECTED, 5 EXPIRED, 6 CANCELLED (bia mộ), 7 COMMITTED (một pha).
CREATE TABLE tx_registry (
    tx_id          uuid        NOT NULL,
    partition_id   int         NOT NULL,
    kind           smallint    NOT NULL,
    state          smallint    NOT NULL CHECK (state BETWEEN 1 AND 7),
    debit_account  uuid,
    credit_account uuid,
    currency       smallint,
    amount         bigint      CHECK (amount IS NULL OR amount >= 0),
    request_hash   bytea,
    expires_at     timestamptz,
    created_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at    timestamptz,
    PRIMARY KEY (tx_id)
) PARTITION BY RANGE (tx_id);

-- Bút toán. Tổng amount của một tx theo từng loại tiền bằng 0. applied = false: bút toán vào tài khoản cộng dồn
-- chưa được bộ áp dụng cộng vào base; bộ áp dụng đánh dấu từng dòng trong cùng transaction cộng base.
CREATE TABLE ledger_entry (
    tx_id      uuid        NOT NULL,
    entry_no   smallint    NOT NULL,
    account_id uuid        NOT NULL,
    currency   smallint    NOT NULL,
    amount     bigint      NOT NULL,
    applied    boolean     NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tx_id, entry_no)
) PARTITION BY RANGE (tx_id);
CREATE INDEX ledger_entry_unapplied ON ledger_entry (account_id) WHERE NOT applied;
CREATE INDEX ledger_entry_account ON ledger_entry (account_id, tx_id);

-- actionId (client) → transferId, mã băm nội dung để phát hiện cùng mã khác nội dung.
CREATE TABLE action_registry (
    action_id    uuid        NOT NULL,
    tx_id        uuid        NOT NULL,
    request_hash bytea       NOT NULL,
    result       smallint,
    created_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (action_id)
) PARTITION BY RANGE (action_id);

-- Outbox ghi cùng transaction; bên nhận chống trùng theo event_id.
CREATE TABLE outbox (
    event_id     uuid        NOT NULL,
    partition_id int         NOT NULL,
    topic        text        NOT NULL,
    payload      bytea       NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    published_at timestamptz,
    PRIMARY KEY (event_id)
) PARTITION BY RANGE (event_id);
CREATE INDEX outbox_unpublished ON outbox (partition_id, event_id) WHERE published_at IS NULL;

-- Cận dưới UUIDv7 của một thời điểm: 48 bit mili giây, các bit còn lại bằng 0.
CREATE FUNCTION bzn_uuid7_lower_bound(p_ts timestamptz) RETURNS uuid
LANGUAGE sql IMMUTABLE AS $$
    SELECT (lpad(to_hex(floor(extract(epoch FROM p_ts) * 1000)::bigint), 12, '0') || repeat('0', 20))::uuid
$$;

-- Tạo trước phân vùng theo tháng (UTC) cho các bảng theo mã UUIDv7.
CREATE FUNCTION bzn_wallet_ensure_partitions(p_from date, p_months int) RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    t       text;
    m       timestamp;
    lo      uuid;
    hi      uuid;
    name    text;
    created int := 0;
BEGIN
    FOREACH t IN ARRAY ARRAY['tx_registry', 'ledger_entry', 'action_registry', 'outbox'] LOOP
        FOR i IN 0 .. p_months - 1 LOOP
            m := date_trunc('month', p_from::timestamp) + make_interval(months => i);
            lo := bzn_uuid7_lower_bound(m AT TIME ZONE 'UTC');
            hi := bzn_uuid7_lower_bound((m + interval '1 month') AT TIME ZONE 'UTC');
            name := t || '_' || to_char(m, 'YYYYMM');
            IF to_regclass(name) IS NULL THEN
                EXECUTE format('CREATE TABLE %I PARTITION OF %I FOR VALUES FROM (%L) TO (%L)', name, t, lo, hi);
                created := created + 1;
            END IF;
        END LOOP;
    END LOOP;
    RETURN created;
END
$$;

-- Thời điểm cũ nhất còn trực tuyến của tx_registry. Mã cũ hơn bị từ chối với TX_EXPIRED, không bao giờ được thực
-- hiện như giao dịch mới sau khi phân vùng cũ đã chuyển ra kho lưu trữ.
CREATE FUNCTION bzn_wallet_oldest_online() RETURNS uuid
LANGUAGE sql STABLE AS $$
    SELECT substring(pg_get_expr(c.relpartbound, c.oid) FROM '\(''([0-9a-f-]+)''\)')::uuid AS lo
      FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
     WHERE i.inhparent = 'tx_registry'::regclass
     ORDER BY lo
     LIMIT 1
$$;

SELECT bzn_wallet_ensure_partitions(((now() AT TIME ZONE 'UTC')::date - interval '1 month')::date, 4);
