-- Chốt và hủy phải khớp đúng chủ khoản giữ ngay trong giao dịch đã kiểm thế hệ phân vùng.
-- Nâng cấp khi đã xả các làn ghi. Chữ ký cũ thiếu danh tính, không cho tiếp tục gọi.
DROP FUNCTION bzn_wallet_settle(uuid,uuid,bigint);
DROP FUNCTION bzn_wallet_cancel(uuid,integer);
ALTER TABLE tx_registry ADD COLUMN cancelled_user bigint
    CHECK(cancelled_user IS NULL OR (kind=1 AND state=6 AND cancelled_user>0));

CREATE OR REPLACE FUNCTION bzn_wallet_hold(p_tx uuid, p_debit uuid, p_credit uuid, p_amount bigint, p_hash bytea,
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
        -- Bia mộ V2 không lưu người chơi. Vẫn chặn giữ muộn, không cấp số dư cho mã bị dùng sai.
        IF t.state = 6 AND t.cancelled_user IS NOT NULL
           AND substring(uuid_send(p_debit) FROM 9) IS DISTINCT FROM int8send(t.cancelled_user) THEN
            RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
            RETURN;
        END IF;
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
CREATE FUNCTION bzn_wallet_settle(p_tx uuid, p_win_tx uuid, p_payout bigint, p_user bigint)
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
    IF p_user IS NULL OR p_user<=0 OR t.partition_id IS DISTINCT FROM (p_user%1024)::int
       OR (t.state=6 AND t.cancelled_user IS NOT NULL AND t.cancelled_user<>p_user)
       OR (t.state<>6 AND (t.currency IS NULL OR t.debit_account IS DISTINCT FROM
           bzn_wallet_account_id(1,p_user,t.currency))) THEN
        RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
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
CREATE FUNCTION bzn_wallet_cancel_for_player(p_tx uuid, p_user bigint)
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
        INSERT INTO tx_registry (tx_id, partition_id, kind, state, finished_at, cancelled_user)
        VALUES (p_tx, (p_user%1024)::int, 1, 6, clock_timestamp(), p_user);
        RETURN QUERY SELECT 0::smallint, 6::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    IF t.kind<>1 OR p_user IS NULL OR p_user<=0 OR t.partition_id IS DISTINCT FROM (p_user%1024)::int
       OR (t.state=6 AND t.cancelled_user IS NOT NULL AND t.cancelled_user<>p_user)
       OR (t.state<>6 AND (t.currency IS NULL OR t.debit_account IS DISTINCT FROM
           bzn_wallet_account_id(1,p_user,t.currency))) THEN
        RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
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
