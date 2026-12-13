-- W0a (kế hoạch engine 1.0, mục 3): ví tự tạo trước phân vùng tháng cho bốn bảng theo mã UUIDv7.
-- V1 chỉ tạo bốn tháng lúc migrate; không có bảo trì thì từ tháng thứ năm mọi lệnh ghi lỗi thiếu phân vùng (23514).
--
-- - Kiểm theo cận thật của phân vùng đang gắn vào đúng bảng cha, không chỉ theo tên.
-- - Tạo bảng riêng rồi ATTACH. ATTACH chỉ giữ khoá SHARE UPDATE EXCLUSIVE trên bảng cha nên không chặn các làn
--   đang ghi; CREATE TABLE ... PARTITION OF cần ACCESS EXCLUSIVE và sẽ dồn hàng đợi khoá trên đường ghi tiền.
-- - Khoá tư vấn chung: nhiều tiến trình ví chạy cùng lúc thì lần lượt kiểm, chỉ một bên tạo.
-- - Bảo trì tự động không tạo tháng cũ hơn tháng trước hoặc cũ hơn phân vùng trực tuyến cũ nhất của chính bảng đó.
--   Tháng đã tách ra kho phải tiếp tục bị từ chối (ADR-0009). Tháng cũ còn hổng chỉ được tạo bằng
--   bzn_wallet_ensure_partitions sau khi người vận hành xác nhận tháng đó chưa từng được lưu trữ.
-- - Lỗi ở một bảng–tháng không làm mất các tháng khác: tháng hiện tại và các tháng tới luôn được thử trước.

-- Thời điểm mang trong 48 bit đầu của UUIDv7 hoặc của cận bzn_uuid7_lower_bound.
CREATE FUNCTION bzn_uuid7_time(p uuid) RETURNS timestamptz
LANGUAGE sql IMMUTABLE AS $$
    SELECT to_timestamp((('x' || lpad(left(replace(p::text, '-', ''), 12), 16, '0'))::bit(64)::bigint) / 1000.0)
$$;

-- Cận [lo, hi) của các phân vùng đang gắn vào bảng cha. Bỏ qua phân vùng đang tách dở (DETACH CONCURRENTLY).
CREATE FUNCTION bzn_wallet_partition_bounds(p_parent regclass) RETURNS TABLE (lo uuid, hi uuid)
LANGUAGE sql STABLE AS $$
    SELECT (r.m)[1]::uuid, (r.m)[2]::uuid
      FROM pg_inherits i
      JOIN pg_class c ON c.oid = i.inhrelid
      CROSS JOIN LATERAL regexp_match(pg_get_expr(c.relpartbound, c.oid),
                                      'FROM \(''([0-9a-f-]+)''\) TO \(''([0-9a-f-]+)''\)') AS r(m)
     WHERE i.inhparent = p_parent AND NOT i.inhdetachpending AND r.m IS NOT NULL
$$;

-- Mốc trực tuyến cũ nhất (ADR-0009) bỏ qua phân vùng đang tách dở: tháng đang chuyển ra kho đã hết hạn với lệnh mới.
CREATE OR REPLACE FUNCTION bzn_wallet_oldest_online() RETURNS uuid
LANGUAGE sql STABLE AS $$
    SELECT b.lo FROM bzn_wallet_partition_bounds('tx_registry'::regclass) b ORDER BY b.lo LIMIT 1
$$;

-- Các tháng UTC mà từng bảng có đúng phân vùng [đầu tháng, đầu tháng sau) đang gắn. Đọc danh mục một lần.
CREATE FUNCTION bzn_wallet_attached_months() RETURNS TABLE (tbl text, month timestamp)
LANGUAGE sql STABLE AS $$
    SELECT x.tbl, x.month
      FROM (SELECT t AS tbl, b.lo, b.hi, date_trunc('month', bzn_uuid7_time(b.lo) AT TIME ZONE 'UTC') AS month
              FROM unnest(ARRAY['tx_registry', 'ledger_entry', 'action_registry', 'outbox']) AS t
              CROSS JOIN LATERAL bzn_wallet_partition_bounds(t::regclass) b) x
     WHERE x.lo = bzn_uuid7_lower_bound(x.month AT TIME ZONE 'UTC')
       AND x.hi = bzn_uuid7_lower_bound((x.month + interval '1 month') AT TIME ZONE 'UTC')
$$;

-- Các tháng mà cả bốn bảng đều có phân vùng đúng tháng.
CREATE FUNCTION bzn_wallet_full_months() RETURNS SETOF timestamp
LANGUAGE sql STABLE AS $$
    SELECT a.month FROM bzn_wallet_attached_months() a GROUP BY a.month HAVING count(DISTINCT a.tbl) = 4
$$;

CREATE FUNCTION bzn_wallet_month_attached(p_month timestamp) RETURNS boolean
LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM bzn_wallet_full_months() m WHERE m = p_month)
$$;

-- Hết khoảng liên tục (UTC) mà cả bốn bảng đã có phân vùng, tính từ tháng chứa p_today. Nếu bằng đầu tháng hiện tại
-- thì chính tháng này đang thiếu: mọi lệnh ghi tiền sẽ bị cơ sở dữ liệu từ chối.
CREATE FUNCTION bzn_wallet_partitions_covered_until(p_today date DEFAULT NULL) RETURNS timestamptz
LANGUAGE sql STABLE AS $$
    WITH full_months AS MATERIALIZED (SELECT m FROM bzn_wallet_full_months() m),
         cur AS (SELECT date_trunc('month', coalesce(p_today, (now() AT TIME ZONE 'UTC')::date)::timestamp) AS month)
    SELECT min(s.month) AT TIME ZONE 'UTC'
      FROM cur CROSS JOIN LATERAL generate_series(cur.month, cur.month + interval '600 months', interval '1 month') AS s(month)
     WHERE NOT EXISTS (SELECT 1 FROM full_months f WHERE f.m = s.month)
$$;

-- Số tháng còn hổng giữa phân vùng trực tuyến cũ nhất của tx_registry và tháng trước tháng p_today, kể cả khi chỉ một
-- bảng thiếu (lưu trữ lệch). Mã thuộc các tháng này không được coi là hết hạn và cũng không được bảo trì tự động tạo
-- bù; lệnh của chúng sẽ chờ người vận hành xử lý.
CREATE FUNCTION bzn_wallet_partition_gaps(p_today date DEFAULT NULL) RETURNS int
LANGUAGE sql STABLE AS $$
    WITH full_months AS MATERIALIZED (SELECT m FROM bzn_wallet_full_months() m)
    SELECT count(*)::int
      FROM generate_series(date_trunc('month', bzn_uuid7_time(bzn_wallet_oldest_online()) AT TIME ZONE 'UTC'),
                           date_trunc('month', coalesce(p_today, (now() AT TIME ZONE 'UTC')::date)::timestamp)
                               - interval '2 months',
                           interval '1 month') AS s(month)
     WHERE NOT EXISTS (SELECT 1 FROM full_months f WHERE f.m = s.month)
$$;

-- Gắn phân vùng tháng p_month cho p_table nếu còn thiếu; trả 1 nếu vừa tạo. Không đoán khi bố trí lệch chuẩn: phân
-- vùng chồng lấn hoặc bảng cùng tên đã tách ra (có thể là tháng đã lưu trữ) đều dừng và báo lỗi.
CREATE FUNCTION bzn_wallet_attach_month(p_table text, p_month timestamp) RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    v_lo   uuid := bzn_uuid7_lower_bound(p_month AT TIME ZONE 'UTC');
    v_hi   uuid := bzn_uuid7_lower_bound((p_month + interval '1 month') AT TIME ZONE 'UTC');
    v_name text := p_table || '_' || to_char(p_month, 'YYYYMM');
BEGIN
    IF p_table NOT IN ('tx_registry', 'ledger_entry', 'action_registry', 'outbox')
            OR p_month <> date_trunc('month', p_month) THEN
        RAISE EXCEPTION 'Phân vùng ví không hợp lệ: % %', p_table, p_month;
    END IF;
    IF EXISTS (SELECT 1 FROM bzn_wallet_partition_bounds(p_table::regclass) b WHERE b.lo = v_lo AND b.hi = v_hi) THEN
        RETURN 0;
    END IF;
    IF EXISTS (SELECT 1 FROM bzn_wallet_partition_bounds(p_table::regclass) b WHERE b.lo < v_hi AND b.hi > v_lo) THEN
        RAISE EXCEPTION 'Phân vùng của % chồng lên tháng % nhưng lệch ranh giới tháng', p_table,
            to_char(p_month, 'YYYY-MM');
    END IF;
    IF to_regclass(v_name) IS NOT NULL THEN
        RAISE EXCEPTION 'Bảng % đã có nhưng không gắn vào %; tháng này có thể đã chuyển ra kho nên không tạo lại',
            v_name, p_table;
    END IF;
    EXECUTE format('CREATE TABLE %I (LIKE %I INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING STORAGE)',
                   v_name, p_table);
    EXECUTE format('ALTER TABLE %I ATTACH PARTITION %I FOR VALUES FROM (%L) TO (%L)', p_table, v_name, v_lo, v_hi);
    RETURN 1;
END
$$;

-- Công cụ cho test và người vận hành: tạo đủ p_months tháng từ p_from, kể cả tháng cũ. Thay bản V1 (theo tên,
-- CREATE TABLE ... PARTITION OF) bằng cùng cách gắn và cùng khoá với bảo trì tự động.
CREATE OR REPLACE FUNCTION bzn_wallet_ensure_partitions(p_from date, p_months int) RETURNS int
LANGUAGE plpgsql
SET lock_timeout = '5s'
AS $$
DECLARE
    t         text;
    v_month   timestamp;
    v_created int := 0;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('bzn-wallet-partitions', 0));
    FOR i IN 0 .. p_months - 1 LOOP
        v_month := date_trunc('month', p_from::timestamp) + make_interval(months => i);
        FOREACH t IN ARRAY ARRAY['tx_registry', 'ledger_entry', 'action_registry', 'outbox'] LOOP
            v_created := v_created + bzn_wallet_attach_month(t, v_month);
        END LOOP;
    END LOOP;
    RETURN v_created;
END
$$;

-- Bảo trì tự động: từ tháng trước tới hết tháng hiện tại + p_ahead. Mỗi bảng không tạo tháng cũ hơn phân vùng
-- trực tuyến cũ nhất của chính nó (các bảng có thể được lưu trữ lệch nhau). Làm tháng hiện tại trước, rồi các tháng
-- tới, cuối cùng tháng trước; mỗi cặp bảng–tháng chạy trong khối riêng nên một chỗ lệch chuẩn (bảng cùng tên đã tách,
-- thiếu quyền...) chỉ được đếm vào failed và ghi vào problems, không chặn các tháng khác. Hết thời gian chờ khoá thì
-- dừng lượt này, để lần sau làm tiếp. Dịch vụ ví gọi lúc khởi động, mỗi giờ và ngay khi một lệnh gặp lỗi thiếu phân
-- vùng; lệnh `maintain` của WalletMain chạy cùng hàm cho bản triển khai mà tài khoản dịch vụ không có quyền đổi cấu trúc.
CREATE FUNCTION bzn_wallet_maintain(p_today date DEFAULT NULL, p_ahead int DEFAULT 3)
    RETURNS TABLE (created int, covered_until timestamptz, gaps int, failed int, problems text)
LANGUAGE plpgsql
SET lock_timeout = '5s'
AS $$
DECLARE
    v_today    date := coalesce(p_today, (now() AT TIME ZONE 'UTC')::date);
    v_current  timestamp := date_trunc('month', v_today::timestamp);
    v_prev     timestamp := v_current - interval '1 month';
    v_tables   text[] := ARRAY['tx_registry', 'ledger_entry', 'action_registry', 'outbox'];
    v_start    timestamp[] := ARRAY[]::timestamp[];
    v_months   timestamp[];
    v_month    timestamp;
    v_created  int := 0;
    v_failed   int := 0;
    v_problems text[] := ARRAY[]::text[];
BEGIN
    IF p_ahead NOT BETWEEN 1 AND 24 THEN
        RAISE EXCEPTION 'Số tháng tạo trước phải thuộc 1..24';
    END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('bzn-wallet-partitions', 0));
    FOR i IN 1 .. 4 LOOP
        v_start := v_start || greatest(v_prev, coalesce(
            (SELECT date_trunc('month', bzn_uuid7_time(b.lo) AT TIME ZONE 'UTC')
               FROM bzn_wallet_partition_bounds(v_tables[i]::regclass) b ORDER BY b.lo LIMIT 1), v_prev));
    END LOOP;
    v_months := ARRAY(SELECT m FROM generate_series(v_current, v_current + make_interval(months => p_ahead),
                                                    interval '1 month') AS m ORDER BY m) || v_prev;
    <<months>>
    FOREACH v_month IN ARRAY v_months LOOP
        FOR i IN 1 .. 4 LOOP
            CONTINUE WHEN v_month < v_start[i];
            BEGIN
                v_created := v_created + bzn_wallet_attach_month(v_tables[i], v_month);
            EXCEPTION
                WHEN lock_not_available THEN
                    v_failed := v_failed + 1;
                    v_problems := v_problems || format('%s %s: %s', v_tables[i], to_char(v_month, 'YYYY-MM'), SQLERRM);
                    EXIT months;
                WHEN OTHERS THEN
                    v_failed := v_failed + 1;
                    v_problems := v_problems || format('%s %s: %s', v_tables[i], to_char(v_month, 'YYYY-MM'), SQLERRM);
            END;
        END LOOP;
    END LOOP;
    RETURN QUERY SELECT v_created, bzn_wallet_partitions_covered_until(v_today), bzn_wallet_partition_gaps(v_today),
                        v_failed, nullif(array_to_string(v_problems, '; '), '');
END
$$;

SELECT bzn_wallet_maintain();
