-- Lệnh đã được hệ thống thu chi xác nhận. Chỉ ghi sổ đối ứng với cổng, không gọi nhà cung cấp.
-- Cùng hợp đồng cột kết quả như credit. tx_registry.kind=7 là rút, account.kind=6 là cổng.
CREATE FUNCTION bzn_wallet_withdraw(p_tx uuid,p_player bigint,p_currency integer,p_gateway bigint,p_amount bigint)
RETURNS TABLE(result smallint,state smallint,available bigint,held bigint,version bigint)
LANGUAGE plpgsql SET search_path=pg_catalog,public AS $$
DECLARE
    who account%ROWTYPE;
    gateway uuid := bzn_wallet_account_id(6,p_gateway,p_currency);
    previous tx_registry%ROWTYPE;
    decision smallint;
BEGIN
    IF uuid_extract_version(p_tx) IS DISTINCT FROM 7 OR p_player IS NULL OR p_player<=0
       OR p_gateway IS NULL OR p_gateway<=0 OR p_amount IS NULL OR p_amount<=0
       OR p_currency IS NULL OR p_currency NOT IN (1,2) THEN
        RAISE EXCEPTION 'invalid wallet withdrawal';
    END IF;
    IF (p_tx>=bzn_wallet_oldest_online()) IS NOT TRUE THEN
        RETURN QUERY SELECT 9::smallint,NULL::smallint,0::bigint,0::bigint,0::bigint;
        RETURN;
    END IF;
    SELECT * INTO who FROM account WHERE account_id=bzn_wallet_account_id(1,p_player,p_currency)
      AND kind=1 AND currency=p_currency AND partition_id=p_player%1024 FOR UPDATE;
    IF NOT FOUND OR NOT EXISTS(SELECT FROM account WHERE account_id=gateway AND kind=6
                               AND aggregate AND currency=p_currency) THEN
        RETURN QUERY SELECT 8::smallint,NULL::smallint,0::bigint,0::bigint,0::bigint;
        RETURN;
    END IF;
    decision := CASE WHEN who.available>=p_amount THEN 7 ELSE 4 END;
    -- Phân xử cả hai phiên dùng chung mã cho hai người chơi khác nhau.
    INSERT INTO tx_registry(tx_id,partition_id,kind,state,debit_account,credit_account,currency,amount,finished_at)
    VALUES(p_tx,who.partition_id,7,decision,who.account_id,gateway,p_currency,p_amount,clock_timestamp())
    ON CONFLICT(tx_id) DO NOTHING;
    IF NOT FOUND THEN
        SELECT * INTO STRICT previous FROM tx_registry WHERE tx_id=p_tx;
        IF previous.kind<>7 OR previous.debit_account IS DISTINCT FROM who.account_id
           OR previous.credit_account IS DISTINCT FROM gateway OR previous.amount IS DISTINCT FROM p_amount
           OR previous.currency IS DISTINCT FROM p_currency THEN
            RETURN QUERY SELECT 3::smallint,NULL::smallint,0::bigint,0::bigint,0::bigint;
        ELSE
            RETURN QUERY SELECT 1::smallint,previous.state,who.available,who.held,who.version;
        END IF;
        RETURN;
    END IF;
    IF decision=4 THEN
        RETURN QUERY SELECT 2::smallint,decision,who.available,who.held,who.version;
        RETURN;
    END IF;
    UPDATE account a SET available=a.available-p_amount,version=a.version+1
        WHERE a.account_id=who.account_id RETURNING * INTO STRICT who;
    INSERT INTO ledger_entry(tx_id,entry_no,account_id,currency,amount)
    VALUES(p_tx,1,who.account_id,p_currency,-p_amount),(p_tx,2,gateway,p_currency,p_amount);
    INSERT INTO aggregate_pending(account_id,tx_id,entry_no,amount) VALUES(gateway,p_tx,2,p_amount);
    PERFORM bzn_wallet_emit(who);
    RETURN QUERY SELECT 0::smallint,decision,who.available,who.held,who.version;
END
$$;
