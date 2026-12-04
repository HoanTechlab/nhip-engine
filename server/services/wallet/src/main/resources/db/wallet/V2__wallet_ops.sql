-- Thao tác ví (S3; kế hoạch bản 2.1 mục 5.1–5.3, 5.6; ADR-0008, ADR-0009).
-- Mỗi thao tác là MỘT hàm, chạy trong transaction của lô gom commit; chủ phân vùng gọi tuần tự nên mỗi tài khoản
-- người chơi có tối đa một transaction đang chạy. Kết quả nghiệp vụ trả bằng mã, không bằng ngoại lệ, để một lệnh
-- sai không làm hỏng cả lô.
--
-- result: 0 OK, 1 DUPLICATE (đã có, trả kết quả cũ), 2 INSUFFICIENT_FUNDS, 3 MISMATCH (cùng mã khác nội dung),
--         5 NOT_FOUND, 6 ALREADY_POSTED, 7 NOT_PENDING (đã kết thúc khác POSTED), 8 NO_ACCOUNT
-- state (tx_registry): 1 PENDING, 2 POSTED, 3 VOIDED, 4 REJECTED, 5 EXPIRED, 6 CANCELLED (bia mộ), 7 COMMITTED
-- kind (tx_registry): 1 HOLD, 3 CREDIT, 4 SPIN

-- Bút toán vào tài khoản cộng dồn chưa cộng vào số dư (5.6). Thay cờ ledger_entry.applied của V1: đo tải (T-S3-6)
-- cho thấy UPDATE cờ trên bảng sổ lớn (ba chỉ mục, phân vùng) là nút cổ chai; chèn rồi xoá trên bảng nhỏ này rẻ hơn
-- nhiều. Ngữ nghĩa giữ nguyên: theo TỪNG bút toán, mỗi bút toán được cộng đúng một lần; bút toán của transaction commit
-- muộn (đảo thứ tự) chưa thấy được thì để lần chạy sau. ledger_entry chỉ còn chèn, không sửa.
DROP INDEX ledger_entry_unapplied;
ALTER TABLE ledger_entry DROP COLUMN applied;
CREATE TABLE aggregate_pending (
    account_id uuid     NOT NULL,
    tx_id      uuid     NOT NULL,
    entry_no   smallint NOT NULL,
    amount     bigint   NOT NULL
);
CREATE INDEX aggregate_pending_account ON aggregate_pending (account_id);

-- Chừa chỗ trong trang để cập nhật số dư là cập nhật HOT (không ghi lại chỉ mục).
ALTER TABLE account SET (fillfactor = 80);

-- Chỉ mục lịch sử theo tài khoản chỉ cho người chơi (loại 1: mã '0001…'). Bút toán của tài khoản cộng dồn (nhà cái,
-- hũ) chiếm gần nửa số dòng và mọi làn chèn vào cùng mép phải của một khoá: đo tải thấy tranh chấp trang chỉ mục
-- (LWLock BufferContent). Lịch sử nhà cái/hũ đọc theo thời gian qua tx_registry/ledger_entry (khoá chính theo UUIDv7).
DROP INDEX ledger_entry_account;
CREATE INDEX ledger_entry_player ON ledger_entry (account_id, tx_id)
    WHERE account_id < '00020000-0000-0000-0000-000000000000';

-- Khoản giữ đang chờ, theo hạn: cho bộ quét hết hạn của chủ phân vùng.
CREATE INDEX tx_registry_pending_expiry ON tx_registry (partition_id, expires_at) WHERE state = 1;

-- Mã tài khoản tất định (khớp bzn.wallet.AccountIds): 16 bit loại | 32 bit 0 | 16 bit tiền tệ ‖ 64 bit mã chủ.
CREATE FUNCTION bzn_wallet_account_id(p_kind int, p_ref bigint, p_currency int) RETURNS uuid
LANGUAGE sql IMMUTABLE AS $$
    SELECT (lpad(to_hex(p_kind), 4, '0') || '00000000' || lpad(to_hex(p_currency), 4, '0')
            || lpad(to_hex(p_ref), 16, '0'))::uuid
$$;

-- Sự kiện số dư vào outbox trong cùng transaction. Nội dung: currency int2, available, held, epoch, version (int8).
-- Chỉ bộ quét hết hạn dùng hàm này. Các thao tác thường trả số dư mới (cả epoch, currency) cho làn, và làn ghi MỘT dòng
-- outbox cho cả lô (topic 'balance-batch'): đo tải cho thấy mỗi lệnh một dòng outbox tốn ghi và tốn bộ chuyển.
CREATE FUNCTION bzn_wallet_emit(a account) RETURNS void
LANGUAGE sql AS $$
    INSERT INTO outbox (event_id, partition_id, topic, payload)
    VALUES (uuidv7(), a.partition_id, 'balance:' || a.owner_ref,
            int2send(a.currency) || int8send(a.available) || int8send(a.held) || int8send(a.epoch)
            || int8send(a.version))
$$;

-- Tài khoản cộng dồn (nhà cái, hũ, bên ngoài...).
CREATE FUNCTION bzn_wallet_open_aggregate(p_kind int, p_ref bigint, p_currency int, p_allow_negative boolean)
    RETURNS uuid
LANGUAGE sql AS $$
    INSERT INTO account (account_id, kind, owner_ref, currency, partition_id, aggregate, allow_negative)
    VALUES (bzn_wallet_account_id(p_kind, p_ref, p_currency), p_kind, p_ref::text, p_currency,
            (p_ref % 1024)::int, true, p_allow_negative)
    ON CONFLICT (kind, owner_ref, currency) DO NOTHING;
    SELECT bzn_wallet_account_id(p_kind, p_ref, p_currency)
$$;

-- Mở hàng loạt tài khoản người chơi [p_from, p_to] và nạp p_initial từ tài khoản bên ngoài (bút toán cân, một
-- chuyển khoản mỗi người). Chỉ dùng để dựng dữ liệu (test, đo tải).
CREATE FUNCTION bzn_wallet_open_players(p_from bigint, p_to bigint, p_currency int, p_initial bigint,
                                        p_external uuid) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    n bigint;
BEGIN
    INSERT INTO account (account_id, kind, owner_ref, currency, partition_id, aggregate, available, version)
    SELECT bzn_wallet_account_id(1, u, p_currency), 1, u::text, p_currency, (u % 1024)::int, false, p_initial, 1
      FROM generate_series(p_from, p_to) AS u;
    GET DIAGNOSTICS n = ROW_COUNT;
    IF p_initial > 0 THEN
        WITH f AS (
            SELECT u, uuidv7() AS tx FROM generate_series(p_from, p_to) AS u
        ), ins AS (
            INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                                     finished_at)
            SELECT tx, (u % 1024)::int, 3, 7, p_external, bzn_wallet_account_id(1, u, p_currency), p_currency,
                   p_initial, clock_timestamp()
              FROM f
            RETURNING tx_id, debit_account, credit_account
        )
        , le AS (
            INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
            SELECT tx_id, 1, debit_account, p_currency, -p_initial FROM ins
            UNION ALL
            SELECT tx_id, 2, credit_account, p_currency, p_initial FROM ins
        )
        INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount)
        SELECT debit_account, tx_id, 1, -p_initial FROM ins;
    END IF;
    RETURN n;
END
$$;

-- Rào phân vùng: chủ mới tăng owner_epoch. Mỗi lô của chủ kiểm owner_epoch (FOR SHARE) trong cùng transaction.
CREATE FUNCTION bzn_wallet_fence(p_parts int[], p_node text)
    RETURNS TABLE (partition_id int, owner_epoch bigint)
LANGUAGE sql AS $$
    UPDATE partition_head h
       SET owner_node = p_node, owner_epoch = h.owner_epoch + 1, updated_at = clock_timestamp()
     WHERE h.partition_id = ANY(p_parts)
    RETURNING h.partition_id, h.owner_epoch
$$;

-- Giữ tạm (chuyển khoản hai pha, pha 1). Gửi lại cùng mã: trả kết quả cũ, không trừ lần hai. Bia mộ (cancel tới
-- trước) chặn hold đến muộn: trả DUPLICATE với state CANCELLED. Không đủ tiền: ghi REJECTED để lần gửi lại trả cùng
-- kết quả.
CREATE FUNCTION bzn_wallet_hold(p_tx uuid, p_debit uuid, p_credit uuid, p_amount bigint, p_hash bytea,
                                p_expires timestamptz)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    t tx_registry%ROWTYPE;
    a account%ROWTYPE;
BEGIN
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
    IF FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_debit;
        RETURN QUERY SELECT (CASE WHEN t.state <> 6 AND t.request_hash IS DISTINCT FROM p_hash THEN 3 ELSE 1 END)
                                ::smallint, t.state, a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    PERFORM 1 FROM account WHERE account_id = p_credit AND aggregate;
    IF NOT FOUND THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    UPDATE account
       SET available = account.available - p_amount, held = account.held + p_amount, version = account.version + 1
     WHERE account_id = p_debit AND kind = 1 AND account.available >= p_amount
    RETURNING * INTO a;
    IF NOT FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_debit AND kind = 1;
        IF NOT FOUND THEN
            RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
            RETURN;
        END IF;
        INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                                 request_hash, finished_at)
        VALUES (p_tx, a.partition_id, 1, 4, p_debit, p_credit, a.currency, p_amount, p_hash, clock_timestamp());
        RETURN QUERY SELECT 2::smallint, 4::smallint, a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                             request_hash, expires_at)
    VALUES (p_tx, a.partition_id, 1, 1, p_debit, p_credit, a.currency, p_amount, p_hash, p_expires);
    RETURN QUERY SELECT 0::smallint, 1::smallint, a.available, a.held, a.version, a.epoch, a.currency;
END
$$;

-- Chốt (pha 2) kèm trả thưởng trong cùng transaction (lô liên kết): post khoản giữ, rồi chuyển nhà cái → người chơi
-- với mã dẫn xuất p_win_tx. Khoản giữ đã hết hạn: trả NOT_PENDING + EXPIRED; phòng tự trả phần thắng ròng (5.2).
CREATE FUNCTION bzn_wallet_settle(p_tx uuid, p_win_tx uuid, p_payout bigint)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    t tx_registry%ROWTYPE;
    w tx_registry%ROWTYPE;
    a account%ROWTYPE;
BEGIN
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx FOR UPDATE;
    IF NOT FOUND OR t.kind <> 1 THEN
        RETURN QUERY SELECT 5::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    IF t.state <> 1 THEN
        SELECT * INTO a FROM account WHERE account_id = t.debit_account;
        IF t.state = 2 THEN
            SELECT * INTO w FROM tx_registry WHERE tx_id = p_win_tx;
            RETURN QUERY SELECT (CASE WHEN (p_payout > 0) = FOUND AND (NOT FOUND OR w.amount = p_payout) THEN 1 ELSE 3
                                      END)::smallint, t.state, a.available, a.held, a.version, a.epoch, a.currency;
        ELSE
            RETURN QUERY SELECT 7::smallint, t.state, a.available, a.held, a.version, a.epoch, a.currency;
        END IF;
        RETURN;
    END IF;
    UPDATE account
       SET held = account.held - t.amount, available = account.available + p_payout, version = account.version + 1
     WHERE account_id = t.debit_account
    RETURNING * INTO a;
    UPDATE tx_registry SET state = 2, finished_at = clock_timestamp() WHERE tx_id = p_tx;
    INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
    VALUES (p_tx, 1, t.debit_account, t.currency, -t.amount),
           (p_tx, 2, t.credit_account, t.currency, t.amount);
    INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount)
    VALUES (t.credit_account, p_tx, 2, t.amount);
    IF p_payout > 0 THEN
        INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                                 finished_at)
        VALUES (p_win_tx, t.partition_id, 3, 7, t.credit_account, t.debit_account, t.currency, p_payout,
                clock_timestamp());
        INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
        VALUES (p_win_tx, 1, t.credit_account, t.currency, -p_payout),
               (p_win_tx, 2, t.debit_account, t.currency, p_payout);
        INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount)
        VALUES (t.credit_account, p_win_tx, 1, -p_payout);
    END IF;
    RETURN QUERY SELECT 0::smallint, 2::smallint, a.available, a.held, a.version, a.epoch, a.currency;
END
$$;

-- cancel(transferId), ngữ nghĩa duy nhất (5.2): đang giữ → huỷ (VOIDED); chưa từng tới → bia mộ (CANCELLED);
-- đã từ chối/huỷ/hết hạn → không làm gì (DUPLICATE); đã chốt → ALREADY_POSTED (không được xảy ra; phải báo động).
CREATE FUNCTION bzn_wallet_cancel(p_tx uuid, p_part int)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    t tx_registry%ROWTYPE;
    a account%ROWTYPE;
BEGIN
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx FOR UPDATE;
    IF NOT FOUND THEN
        INSERT INTO tx_registry (tx_id, partition_id, kind, state, finished_at)
        VALUES (p_tx, p_part, 1, 6, clock_timestamp());
        RETURN QUERY SELECT 0::smallint, 6::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    IF t.state = 1 THEN
        UPDATE account
           SET available = account.available + t.amount, held = account.held - t.amount,
               version = account.version + 1
         WHERE account_id = t.debit_account
        RETURNING * INTO a;
        UPDATE tx_registry SET state = 3, finished_at = clock_timestamp() WHERE tx_id = p_tx;
        RETURN QUERY SELECT 0::smallint, 3::smallint, a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    SELECT * INTO a FROM account WHERE account_id = t.debit_account;
    RETURN QUERY SELECT (CASE WHEN t.state IN (2, 7) THEN 6 ELSE 1 END)::smallint, t.state, a.available, a.held,
                        a.version, a.epoch, a.currency;
END
$$;

-- Chuyển một pha từ tài khoản cộng dồn (nhà cái, bên ngoài) sang người chơi: thưởng ròng khi khoản giữ hết hạn,
-- nạp tiền.
CREATE FUNCTION bzn_wallet_credit(p_tx uuid, p_debit uuid, p_credit uuid, p_amount bigint, p_hash bytea)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    t tx_registry%ROWTYPE;
    a account%ROWTYPE;
BEGIN
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
    IF FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_credit;
        RETURN QUERY SELECT (CASE WHEN t.request_hash IS DISTINCT FROM p_hash THEN 3 ELSE 1 END)::smallint, t.state,
                            a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    PERFORM 1 FROM account WHERE account_id = p_debit AND aggregate;
    IF NOT FOUND THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    UPDATE account SET available = account.available + p_amount, version = account.version + 1
     WHERE account_id = p_credit AND kind = 1
    RETURNING * INTO a;
    IF NOT FOUND THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                             request_hash, finished_at)
    VALUES (p_tx, a.partition_id, 3, 7, p_debit, p_credit, a.currency, p_amount, p_hash, clock_timestamp());
    INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
    VALUES (p_tx, 1, p_debit, a.currency, -p_amount),
           (p_tx, 2, p_credit, a.currency, p_amount);
    INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount) VALUES (p_debit, p_tx, 1, -p_amount);
    RETURN QUERY SELECT 0::smallint, 7::smallint, a.available, a.held, a.version, a.epoch, a.currency;
END
$$;

-- Lượt chơi tức thời (5.2): MỘT lô liên kết nguyên tử: trừ cược + cộng thưởng + đóng góp hũ (nhà cái → hũ, vào tài
-- khoản cộng dồn). Chống trùng theo actionId (action_registry) và theo mã chuyển khoản. Không đủ tiền: ghi REJECTED.
CREATE FUNCTION bzn_wallet_spin(p_action uuid, p_tx uuid, p_player uuid, p_house uuid, p_pot uuid, p_bet bigint,
                                p_win bigint, p_contribution bigint, p_hash bytea)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    r action_registry%ROWTYPE;
    t tx_registry%ROWTYPE;
    a account%ROWTYPE;
BEGIN
    -- ledger_entry không có khoá ngoại (bảng phân vùng, đường nóng): kiểm tài khoản cộng dồn nhận bút toán trước khi
    -- ghi gì, nếu không bộ áp dụng sẽ không bao giờ cộng được bút toán đó và tổng sổ lệch.
    PERFORM 1 FROM account WHERE account_id = p_house AND aggregate;
    IF NOT FOUND OR (p_contribution > 0 AND NOT EXISTS (SELECT 1 FROM account
                                                          WHERE account_id = p_pot AND aggregate)) THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    IF p_action IS NOT NULL THEN
        INSERT INTO action_registry (action_id, tx_id, request_hash) VALUES (p_action, p_tx, p_hash)
        ON CONFLICT (action_id) DO NOTHING;
        IF NOT FOUND THEN
            SELECT * INTO r FROM action_registry WHERE action_id = p_action;
            SELECT * INTO a FROM account WHERE account_id = p_player;
            IF r.tx_id <> p_tx OR r.request_hash <> p_hash THEN
                RETURN QUERY SELECT 3::smallint, NULL::smallint, a.available, a.held, a.version, a.epoch, a.currency;
                RETURN;
            END IF;
            SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
            RETURN QUERY SELECT 1::smallint, t.state, a.available, a.held, a.version, a.epoch, a.currency;
            RETURN;
        END IF;
    END IF;
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
    IF FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_player;
        RETURN QUERY SELECT (CASE WHEN t.request_hash IS DISTINCT FROM p_hash THEN 3 ELSE 1 END)::smallint, t.state,
                            a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    UPDATE account
       SET available = account.available - p_bet + p_win, version = account.version + 1
     WHERE account_id = p_player AND kind = 1 AND account.available >= p_bet
    RETURNING * INTO a;
    IF NOT FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_player AND kind = 1;
        IF NOT FOUND THEN
            RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
            RETURN;
        END IF;
        INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                                 request_hash, finished_at)
        VALUES (p_tx, a.partition_id, 4, 4, p_player, p_house, a.currency, p_bet, p_hash, clock_timestamp());
        RETURN QUERY SELECT 2::smallint, 4::smallint, a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    INSERT INTO tx_registry (tx_id, partition_id, kind, state, debit_account, credit_account, currency, amount,
                             request_hash, finished_at)
    VALUES (p_tx, a.partition_id, 4, 7, p_player, p_house, a.currency, p_bet, p_hash, clock_timestamp());
    INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
    VALUES (p_tx, 1, p_player, a.currency, p_win - p_bet),
           (p_tx, 2, p_house, a.currency, p_bet - p_win - p_contribution);
    INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount)
    VALUES (p_house, p_tx, 2, p_bet - p_win - p_contribution);
    IF p_contribution > 0 THEN
        INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
        VALUES (p_tx, 3, p_pot, a.currency, p_contribution);
        INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount)
        VALUES (p_pot, p_tx, 3, p_contribution);
    END IF;
    RETURN QUERY SELECT 0::smallint, 7::smallint, a.available, a.held, a.version, a.epoch, a.currency;
END
$$;

-- Hết hạn khoản giữ (chủ phân vùng gọi tuần tự với post/void: ai tới trước thắng). Trả tiền giữ về người chơi.
CREATE FUNCTION bzn_wallet_expire(p_parts int[], p_limit int) RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    r record;
    a account%ROWTYPE;
    n int := 0;
BEGIN
    FOR r IN SELECT tx_id, debit_account, amount FROM tx_registry
              WHERE state = 1 AND partition_id = ANY(p_parts) AND expires_at <= clock_timestamp()
              ORDER BY expires_at
              LIMIT p_limit
              FOR UPDATE SKIP LOCKED LOOP
        UPDATE account SET available = available + r.amount, held = held - r.amount, version = version + 1
         WHERE account_id = r.debit_account
        RETURNING * INTO a;
        UPDATE tx_registry SET state = 5, finished_at = clock_timestamp() WHERE tx_id = r.tx_id;
        PERFORM bzn_wallet_emit(a);
        n := n + 1;
    END LOOP;
    RETURN n;
END
$$;

-- Bộ áp dụng cho một tài khoản cộng dồn (5.1, 5.6): xoá TỪNG bút toán chờ đang thấy được và cộng tổng vào số dư trong
-- cùng transaction. Bút toán của giao dịch commit muộn (đảo thứ tự) chưa thấy được nên ở lại cho lần chạy sau; hai bộ
-- áp dụng chạy chồng (lúc chuyển chủ) cũng không cộng một bút toán hai lần vì DELETE khoá dòng.
CREATE FUNCTION bzn_wallet_apply(p_account uuid) RETURNS TABLE (applied bigint, base bigint)
LANGUAGE plpgsql AS $$
#variable_conflict use_column
DECLARE
    total bigint;
    n bigint;
    a account%ROWTYPE;
BEGIN
    WITH d AS (
        DELETE FROM aggregate_pending WHERE account_id = p_account RETURNING amount
    )
    SELECT coalesce(sum(amount), 0), count(*) INTO total, n FROM d;
    IF n > 0 THEN
        UPDATE account SET available = account.available + total, version = account.version + 1
         WHERE account_id = p_account
        RETURNING * INTO a;
    ELSE
        SELECT * INTO a FROM account WHERE account_id = p_account;
    END IF;
    RETURN QUERY SELECT n, a.available;
END
$$;
