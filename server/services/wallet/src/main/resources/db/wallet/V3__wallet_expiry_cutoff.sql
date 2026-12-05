-- Tận dụng chỉ mục một phần tx_registry_pending_expiry (đã có từ V2), không thêm chi phí duy trì chỉ mục.
-- Cố định mốc trong mỗi câu lệnh để dùng điều kiện phạm vi của chỉ mục. Khoản vừa tới hạn sau mốc
-- này được xét ở lượt tiếp theo. Caller vẫn phải giữ khoá epoch tới khi kết thúc giao dịch.
CREATE OR REPLACE FUNCTION bzn_wallet_expire(p_parts int[], p_limit int) RETURNS int
LANGUAGE plpgsql AS $$
DECLARE
    r record;
    a account%ROWTYPE;
    n int := 0;
BEGIN
    FOR r IN SELECT tx_id, debit_account, amount FROM tx_registry
              WHERE state = 1 AND partition_id = ANY(p_parts) AND expires_at <= statement_timestamp()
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
