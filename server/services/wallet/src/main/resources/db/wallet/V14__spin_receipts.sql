-- ADR-0009. Trả trùng chỉ khi giao dịch và biên nhận cùng khớp.
CREATE OR REPLACE FUNCTION bzn_wallet_post_spin(p_action uuid, p_tx uuid, p_player uuid, p_house uuid, p_pot uuid, p_bet bigint,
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
    -- Mã thao tác không thay thế biên nhận giao dịch. Đọc trước khi giành action_id
    -- để không gắn một action mới vào giao dịch của người khác hoặc một khoản giữ.
    SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
    IF FOUND AND (t.kind <> 4 OR t.state NOT IN (4, 7) OR t.debit_account IS DISTINCT FROM p_player
                  OR t.request_hash IS DISTINCT FROM p_hash) THEN
        RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    PERFORM 1 FROM account WHERE account_id = p_house AND kind=2 AND aggregate;
    IF NOT FOUND OR (p_contribution > 0 AND NOT EXISTS (SELECT FROM account
                        WHERE account_id = p_pot AND kind=3 AND aggregate)) THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint;
        RETURN;
    END IF;
    IF p_action IS NOT NULL THEN
        INSERT INTO action_registry (action_id, tx_id, request_hash) VALUES (p_action, p_tx, p_hash)
        ON CONFLICT (action_id) DO NOTHING;
        IF NOT FOUND THEN
            SELECT * INTO r FROM action_registry WHERE action_id = p_action;
            IF NOT FOUND OR r.tx_id IS DISTINCT FROM p_tx OR r.request_hash IS DISTINCT FROM p_hash THEN
                RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                                    NULL::smallint;
                RETURN;
            END IF;
            -- Có thể vừa chờ một làn khác. Không tin dấu cũ thiếu giao dịch đi kèm.
            IF t.tx_id IS NULL THEN
                SELECT * INTO t FROM tx_registry WHERE tx_id = p_tx;
                IF NOT FOUND OR t.kind <> 4 OR t.state NOT IN (4, 7) OR t.debit_account IS DISTINCT FROM p_player
                   OR t.request_hash IS DISTINCT FROM p_hash THEN
                    RETURN QUERY SELECT 3::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                                        NULL::smallint;
                    RETURN;
                END IF;
            END IF;
        END IF;
    END IF;
    IF t.tx_id IS NOT NULL THEN
        SELECT * INTO a FROM account WHERE account_id = p_player;
        RETURN QUERY SELECT 1::smallint, t.state, a.available, a.held, a.version, a.epoch, a.currency;
        RETURN;
    END IF;
    UPDATE account
       SET available = account.available - p_bet + p_win, version = account.version + 1
     WHERE account_id = p_player AND kind = 1 AND account.available >= p_bet
    RETURNING * INTO a;
    IF NOT FOUND THEN
        SELECT * INTO a FROM account WHERE account_id = p_player AND kind = 1;
        IF NOT FOUND THEN
            -- Chỉ tới đây nếu chính lần gọi này vừa thêm action_id. Chưa có biến động.
            IF p_action IS NOT NULL THEN
                DELETE FROM action_registry WHERE action_id=p_action AND tx_id=p_tx;
            END IF;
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
