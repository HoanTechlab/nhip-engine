-- Mỗi chặng qua tài khoản trung chuyển cân riêng, chỉ sửa số dư của một chủ phân vùng.
ALTER TABLE account DROP CONSTRAINT account_kind_check;
ALTER TABLE account ADD CONSTRAINT account_kind_check CHECK(kind BETWEEN 1 AND 7);
SELECT bzn_wallet_open_aggregate(7,1024,1,false);
SELECT bzn_wallet_open_aggregate(7,1024,2,false);

CREATE TABLE wallet_transfer (
    request_id uuid PRIMARY KEY CHECK(uuid_extract_version(request_id) IS NOT DISTINCT FROM 7),
    source_id uuid NOT NULL REFERENCES account(account_id),
    destination_id uuid NOT NULL REFERENCES account(account_id),
    source_part int NOT NULL REFERENCES partition_head(partition_id),
    destination_part int NOT NULL REFERENCES partition_head(partition_id),
    currency smallint NOT NULL CHECK(currency IN (1,2)),
    amount bigint NOT NULL CHECK(amount > 0),
    debit_id uuid NOT NULL UNIQUE DEFAULT uuidv7(),
    credit_id uuid NOT NULL UNIQUE DEFAULT uuidv7(),
    stage text NOT NULL DEFAULT 'REQUESTED' CHECK(stage IN ('REQUESTED','IN_TRANSIT','COMPLETED','REJECTED')),
    next_part int GENERATED ALWAYS AS (
        CASE stage WHEN 'REQUESTED' THEN source_part WHEN 'IN_TRANSIT' THEN destination_part END
    ) STORED,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    debit_epoch bigint,
    credit_epoch bigint,
    CHECK(source_id<>destination_id AND debit_id<>credit_id),
    CHECK((stage='REQUESTED')=(debit_epoch IS NULL)),
    CHECK((stage='COMPLETED')=(credit_epoch IS NOT NULL))
);
CREATE INDEX wallet_transfer_ready ON wallet_transfer(next_part,request_id) WHERE next_part IS NOT NULL;

-- Chỉ nhận một bước. Tranh chấp mã hoặc chủ cũ không được chuyển sang sửa phân vùng kế tiếp.
CREATE FUNCTION bzn_wallet_transfer_step(p_request uuid,p_part int,p_owner text,p_epoch bigint)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE
    t wallet_transfer%ROWTYPE;
    who account%ROWTYPE;
    sending boolean;
    leg uuid;
    clearing uuid;
    delta bigint;
    status text;
BEGIN
    SELECT * INTO STRICT t FROM wallet_transfer WHERE request_id=p_request FOR UPDATE;
    IF t.next_part IS NULL OR t.next_part<>p_part THEN RETURN t.stage; END IF;
    PERFORM FROM partition_head h WHERE h.partition_id=p_part AND h.owner_node=p_owner
        AND h.owner_epoch=p_epoch AND p_epoch>0 FOR SHARE;
    IF NOT FOUND THEN RAISE EXCEPTION 'stale transfer owner' USING ERRCODE='40001'; END IF;

    sending := t.stage='REQUESTED';
    leg := CASE WHEN sending THEN t.debit_id ELSE t.credit_id END;
    delta := CASE WHEN sending THEN -t.amount ELSE t.amount END;
    clearing := bzn_wallet_account_id(7,1024,t.currency);
    SELECT * INTO STRICT who FROM account WHERE account_id=CASE WHEN sending THEN t.source_id ELSE t.destination_id END
        AND kind=1 AND partition_id=p_part AND currency=t.currency FOR UPDATE;
    IF sending AND who.available<t.amount THEN
        status := 'REJECTED';
    ELSE
        UPDATE account SET available=available+delta, version=version+1
            WHERE account_id=who.account_id RETURNING * INTO who;
        PERFORM bzn_wallet_emit(who);
        status := CASE WHEN sending THEN 'IN_TRANSIT' ELSE 'COMPLETED' END;
    END IF;
    INSERT INTO tx_registry(tx_id,partition_id,kind,state,debit_account,credit_account,currency,amount,finished_at)
        VALUES(leg,p_part,5,CASE WHEN status='REJECTED' THEN 4 ELSE 7 END,
               CASE WHEN sending THEN who.account_id ELSE clearing END,
               CASE WHEN sending THEN clearing ELSE who.account_id END,t.currency,t.amount,clock_timestamp());
    IF status<>'REJECTED' THEN
        INSERT INTO ledger_entry(tx_id,entry_no,account_id,currency,amount)
            VALUES(leg,1,who.account_id,t.currency,delta),(leg,2,clearing,t.currency,-delta);
        INSERT INTO aggregate_pending(account_id,tx_id,entry_no,amount) VALUES(clearing,leg,2,-delta);
    END IF;
    UPDATE wallet_transfer SET stage=status,updated_at=clock_timestamp(),
        debit_epoch=CASE WHEN sending THEN p_epoch ELSE debit_epoch END,
        credit_epoch=CASE WHEN sending THEN NULL ELSE p_epoch END WHERE request_id=p_request;
    RETURN status;
END
$$;

-- Mỗi loại tiền phải có chênh lệch bằng không, kể cả khi chưa áp dụng bút toán cộng dồn.
CREATE VIEW wallet_transfer_audit AS
SELECT a.currency, a.available + coalesce((SELECT sum(p.amount) FROM aggregate_pending p
    WHERE p.account_id=a.account_id),0) AS clearing,
    coalesce((SELECT sum(t.amount) FROM wallet_transfer t WHERE t.currency=a.currency AND stage='IN_TRANSIT'),0) AS in_transit
FROM account a WHERE kind=7 AND owner_ref='1024';
