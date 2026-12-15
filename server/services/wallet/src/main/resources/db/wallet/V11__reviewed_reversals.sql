-- Không có hạn mức mặc định. Hai người dùng hai tài khoản DB riêng đã được cấp quyền.
CREATE TABLE wallet_review_limit (
    currency smallint PRIMARY KEY CHECK(currency IN (1,2)),
    per_order bigint NOT NULL CHECK(per_order>0),
    per_day bigint NOT NULL CHECK(per_day>=per_order),
    usage_day date,
    consumed bigint NOT NULL DEFAULT 0 CHECK(consumed>=0)
);
CREATE TABLE wallet_review (
    review_id uuid PRIMARY KEY CHECK(uuid_extract_version(review_id) IS NOT DISTINCT FROM 7),
    original uuid NOT NULL REFERENCES wallet_transfer(request_id),
    currency smallint NOT NULL,
    amount bigint NOT NULL CHECK(amount>0),
    maker name NOT NULL,
    reason text NOT NULL CHECK(length(trim(reason)) BETWEEN 1 AND 240),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    reviewer name CHECK(reviewer<>maker),
    decision text CHECK(decision IN ('APPROVE','DECLINE')),
    note text CHECK(length(trim(note)) BETWEEN 1 AND 240),
    decided_at timestamptz,
    refund_id uuid UNIQUE,
    queued_at timestamptz,
    CHECK((decision IS NULL)=(reviewer IS NULL)),
    CHECK((decision IS NOT DISTINCT FROM 'APPROVE')=(refund_id IS NOT NULL))
);
CREATE UNIQUE INDEX wallet_review_original ON wallet_review(original) WHERE decision IS DISTINCT FROM 'DECLINE';
CREATE INDEX wallet_review_ready ON wallet_review(review_id) WHERE refund_id IS NOT NULL AND queued_at IS NULL;
CREATE INDEX wallet_review_daily ON wallet_review(currency,decided_at) WHERE decision='APPROVE';

-- Chỉ hoàn nguyên lần chuyển giữa người chơi, không cho sửa tiền ký quỹ hoặc kết quả ván.
CREATE FUNCTION bzn_request_reversal(p_review uuid,p_original uuid,p_reason text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    saved wallet_review%ROWTYPE;
    original_tx wallet_transfer%ROWTYPE;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('review:' || p_review::text,0));
    SELECT * INTO saved FROM wallet_review WHERE review_id=p_review;
    IF FOUND THEN
        IF saved.maker=session_user AND saved.original=p_original AND saved.reason=p_reason THEN RETURN; END IF;
        RAISE EXCEPTION 'review mismatch';
    END IF;
    SELECT t.* INTO STRICT original_tx FROM wallet_transfer t
        JOIN account a ON a.account_id=t.source_id AND a.kind=1
        JOIN account b ON b.account_id=t.destination_id AND b.kind=1
        JOIN wallet_review_limit l ON l.currency=t.currency AND l.per_order>=t.amount
        WHERE t.request_id=p_original AND t.stage='COMPLETED'
        AND NOT EXISTS(SELECT FROM wallet_review WHERE refund_id=p_original);
    INSERT INTO wallet_review(review_id,original,currency,amount,maker,reason)
        VALUES(p_review,p_original,original_tx.currency,original_tx.amount,session_user,p_reason);
END
$$;
REVOKE ALL ON FUNCTION bzn_request_reversal(uuid,uuid,text) FROM PUBLIC;

CREATE FUNCTION bzn_decide_reversal(p_review uuid,p_decision text,p_note text) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    task wallet_review%ROWTYPE;
    policy wallet_review_limit%ROWTYPE;
    result uuid;
    moment timestamptz;
BEGIN
    SELECT * INTO STRICT task FROM wallet_review WHERE review_id=p_review FOR UPDATE;
    IF task.maker=session_user OR p_decision IS NULL OR p_decision NOT IN ('APPROVE','DECLINE')
       OR p_note IS NULL THEN RAISE EXCEPTION 'invalid review'; END IF;
    IF task.decision IS NOT NULL THEN
        IF task.reviewer=session_user AND task.decision=p_decision AND task.note=p_note THEN RETURN task.refund_id; END IF;
        RAISE EXCEPTION 'already decided';
    END IF;
    IF p_decision='APPROVE' THEN
        -- Khóa theo loại tiền để hai quyết định không dùng trùng phần hạn mức còn lại.
        SELECT * INTO STRICT policy FROM wallet_review_limit WHERE currency=task.currency FOR UPDATE;
        moment := clock_timestamp();
        IF policy.usage_day IS DISTINCT FROM (moment AT TIME ZONE 'UTC')::date THEN
            policy.consumed := 0;
        END IF;
        IF task.amount>policy.per_order OR task.amount>policy.per_day-policy.consumed THEN
            RAISE EXCEPTION 'reversal limit';
        END IF;
        UPDATE wallet_review_limit SET usage_day=(moment AT TIME ZONE 'UTC')::date,consumed=policy.consumed+task.amount
            WHERE currency=task.currency;
        result := uuidv7();
    END IF;
    UPDATE wallet_review SET reviewer=session_user,decision=p_decision,note=p_note,
        decided_at=coalesce(moment,clock_timestamp()),refund_id=result WHERE review_id=p_review;
    RETURN result;
END
$$;
REVOKE ALL ON FUNCTION bzn_decide_reversal(uuid,text,text) FROM PUBLIC;

CREATE VIEW wallet_review_status AS
SELECT r.*,t.stage,t.debit_id,t.credit_id FROM wallet_review r LEFT JOIN wallet_transfer t ON t.request_id=r.refund_id;

CREATE VIEW wallet_round_trace AS
SELECT r.table_id,r.round_no,r.request_id AS decision_id,r.tx_id,r.settled_at,r.fee AS round_fee,
    s.player_id,s.entry_id,s.exit_id,s.currency,s.buy_in,x.delta,s.cash_out,s.phase
FROM wallet_table_round r CROSS JOIN LATERAL unnest(r.entries,r.changes) x(entry_id,delta)
JOIN wallet_seat_balance s ON s.entry_id=x.entry_id AND s.table_id=r.table_id;
