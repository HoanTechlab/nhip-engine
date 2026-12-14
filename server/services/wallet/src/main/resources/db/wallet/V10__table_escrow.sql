-- Một tài khoản tách biệt cho mỗi lần nhận ghế, cùng phân vùng với bàn.
ALTER TABLE account DROP CONSTRAINT account_kind_check;
ALTER TABLE account ADD CONSTRAINT account_kind_check CHECK(kind BETWEEN 1 AND 8);
CREATE SEQUENCE wallet_seat_number;
CREATE TABLE wallet_game_table (
    table_id bigint PRIMARY KEY CHECK(table_id>0),
    currency smallint NOT NULL CHECK(currency IN (1,2)),
    last_round bigint NOT NULL DEFAULT 0
);
-- Không cho mã của lượt vào biến thành mã hoàn hoặc quyết toán.
CREATE TABLE wallet_escrow_command (
    request_id uuid PRIMARY KEY CHECK(uuid_extract_version(request_id) IS NOT DISTINCT FROM 7),
    table_id bigint NOT NULL CHECK(table_id>0),
    operation text NOT NULL CHECK(operation IN ('ENTER','EXIT','SETTLE'))
);
CREATE TABLE wallet_seat (
    entry_id uuid PRIMARY KEY REFERENCES wallet_transfer(request_id) DEFERRABLE INITIALLY DEFERRED,
    table_id bigint NOT NULL REFERENCES wallet_game_table(table_id),
    position integer NOT NULL CHECK(position>=0),
    player_id bigint NOT NULL CHECK(player_id>0),
    buy_in bigint NOT NULL CHECK(buy_in>0),
    account_id uuid NOT NULL UNIQUE REFERENCES account(account_id),
    exit_id uuid UNIQUE,
    cash_out bigint CHECK(cash_out>=0),
    released boolean NOT NULL DEFAULT false,
    CHECK ((exit_id IS NULL)=(cash_out IS NULL))
);
CREATE UNIQUE INDEX wallet_seat_position ON wallet_seat(table_id,position) WHERE NOT released;
CREATE UNIQUE INDEX wallet_seat_player ON wallet_seat(table_id,player_id) WHERE NOT released;
CREATE TABLE wallet_table_round (
    request_id uuid PRIMARY KEY,
    table_id bigint NOT NULL REFERENCES wallet_game_table(table_id),
    round_no bigint NOT NULL CHECK(round_no>0),
    entries uuid[] NOT NULL,
    changes bigint[] NOT NULL,
    fee bigint NOT NULL CHECK(fee>=0),
    tx_id uuid UNIQUE NOT NULL DEFAULT uuidv7(),
    settled_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(table_id,round_no)
);
CREATE VIEW wallet_seat_balance AS
SELECT s.*,t.currency,a.available,
       CASE WHEN i.stage='REJECTED' THEN 'DECLINED'
            WHEN i.stage<>'COMPLETED' THEN 'FUNDING'
            WHEN s.exit_id IS NULL THEN 'ACTIVE'
            WHEN s.cash_out=0 OR o.stage='COMPLETED' THEN 'CLOSED'
            ELSE 'RETURNING' END AS phase
FROM wallet_seat s JOIN wallet_game_table t USING(table_id) JOIN account a USING(account_id)
JOIN wallet_transfer i ON i.request_id=s.entry_id LEFT JOIN wallet_transfer o ON o.request_id=s.exit_id;

-- Lệnh bền đã được thực hiện phải khớp tất cả tham số, kể cả sau khi ghế có người khác.
CREATE FUNCTION bzn_wallet_seat_enter(p_id uuid,p_table bigint,p_seat integer,p_user bigint,p_currency int,p_amount bigint)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    part int := (p_table%1024)::int;
    ref bigint;
    seat uuid;
    player uuid := bzn_wallet_account_id(1,p_user,p_currency);
    previous wallet_seat%ROWTYPE;
BEGIN
    INSERT INTO wallet_game_table(table_id,currency) VALUES(p_table,p_currency) ON CONFLICT DO NOTHING;
    PERFORM FROM wallet_game_table WHERE table_id=p_table AND currency=p_currency FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'table currency mismatch'; END IF;
    SELECT * INTO previous FROM wallet_seat WHERE entry_id=p_id;
    IF FOUND THEN
        IF (previous.table_id,previous.position,previous.player_id,previous.buy_in) IS DISTINCT FROM
           (p_table,p_seat,p_user,p_amount) THEN RAISE EXCEPTION 'entry mismatch'; END IF;
        RETURN;
    END IF;
    UPDATE wallet_seat s SET released=true FROM wallet_seat_balance b
     WHERE s.entry_id=b.entry_id AND s.table_id=p_table AND NOT s.released
       AND b.phase IN ('DECLINED','CLOSED') AND (s.position=p_seat OR s.player_id=p_user);
    ref := nextval('wallet_seat_number')*1024+part;
    seat := bzn_wallet_account_id(8,ref,p_currency);
    INSERT INTO account(account_id,kind,owner_ref,currency,partition_id,aggregate,allow_negative)
         VALUES(seat,8,ref::text,p_currency,part,true,false);
    INSERT INTO wallet_seat(entry_id,table_id,position,player_id,buy_in,account_id)
         VALUES(p_id,p_table,p_seat,p_user,p_amount,seat);
    INSERT INTO wallet_transfer(request_id,source_id,destination_id,source_part,destination_part,currency,amount)
         VALUES(p_id,player,seat,(p_user%1024)::int,part,p_currency,p_amount);
END
$$;

CREATE FUNCTION bzn_wallet_seat_leave(p_id uuid,p_table bigint,p_entry uuid,p_user bigint)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    seat wallet_seat_balance%ROWTYPE;
BEGIN
    PERFORM FROM wallet_game_table WHERE table_id=p_table FOR UPDATE;
    SELECT * INTO STRICT seat FROM wallet_seat_balance
     WHERE table_id=p_table AND entry_id=p_entry AND player_id=p_user;
    IF seat.exit_id=p_id THEN RETURN; END IF;
    IF seat.phase<>'ACTIVE' OR seat.released THEN RAISE EXCEPTION 'seat unavailable'; END IF;
    UPDATE wallet_seat SET exit_id=p_id,cash_out=seat.available WHERE entry_id=p_entry;
    IF seat.available>0 THEN
        INSERT INTO wallet_transfer(request_id,source_id,destination_id,source_part,destination_part,currency,amount)
            VALUES(p_id,seat.account_id,bzn_wallet_account_id(1,p_user,seat.currency),
                   (p_table%1024)::int,(p_user%1024)::int,seat.currency,seat.available);
    END IF;
END
$$;

-- Một ván, một giao dịch và các bút toán cân bằng. Mỗi thay đổi tham chiếu lần nhận ghế.
CREATE FUNCTION bzn_wallet_table_settle(p_id uuid,p_table bigint,p_round bigint,p_entries uuid[],
                                        p_changes bigint[],p_fee bigint)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE
    game wallet_game_table%ROWTYPE;
    previous wallet_table_round%ROWTYPE;
    seat wallet_seat_balance%ROWTYPE;
    leg uuid;
    fees uuid;
    part int := (p_table%1024)::int;
    n int := cardinality(p_entries);
    i int;
    total bigint;
BEGIN
    SELECT * INTO STRICT game FROM wallet_game_table WHERE table_id=p_table FOR UPDATE;
    SELECT * INTO previous FROM wallet_table_round WHERE request_id=p_id;
    IF FOUND THEN
        IF (previous.table_id,previous.round_no,previous.entries,previous.changes,previous.fee)
           IS DISTINCT FROM (p_table,p_round,p_entries,p_changes,p_fee) THEN
            RAISE EXCEPTION 'settlement mismatch';
        END IF;
        RETURN false;
    END IF;
    IF p_round<>game.last_round+1 OR n<2 OR n>32766 OR n<>cardinality(p_changes) OR p_fee<0
       OR (SELECT count(DISTINCT x) FROM unnest(p_entries) x)<>n
       OR (SELECT count(x) FROM unnest(p_changes) x)<>n
       OR (SELECT sum(x) FROM unnest(p_changes) x)+p_fee<>0
       THEN RAISE EXCEPTION 'invalid or unbalanced settlement'; END IF;

    INSERT INTO wallet_table_round(request_id,table_id,round_no,entries,changes,fee)
         VALUES(p_id,p_table,p_round,p_entries,p_changes,p_fee) RETURNING tx_id INTO leg;
    SELECT coalesce(sum(-x::numeric),0) INTO total FROM unnest(p_changes) x WHERE x<0;
    INSERT INTO tx_registry(tx_id,partition_id,kind,state,currency,amount,finished_at)
         VALUES(leg,part,6,7,game.currency,total,clock_timestamp());

    FOR i IN 1..n LOOP
        SELECT * INTO STRICT seat FROM wallet_seat_balance WHERE entry_id=p_entries[i]
            AND table_id=p_table AND phase='ACTIVE' AND NOT released;
        UPDATE account SET available=available+p_changes[i],version=version+1
          WHERE account_id=seat.account_id AND kind=8 AND currency=game.currency
            AND partition_id=part AND available+p_changes[i]>=0;
        IF NOT FOUND THEN RAISE EXCEPTION 'insufficient escrow'; END IF;
        INSERT INTO ledger_entry(tx_id,entry_no,account_id,currency,amount)
             VALUES(leg,i,seat.account_id,game.currency,p_changes[i]);
    END LOOP;
    IF p_fee>0 THEN
        fees := bzn_wallet_open_aggregate(4,p_table,game.currency,false);
        INSERT INTO ledger_entry(tx_id,entry_no,account_id,currency,amount)
             VALUES(leg,n+1,fees,game.currency,p_fee);
        INSERT INTO aggregate_pending(account_id,tx_id,entry_no,amount)
             VALUES(fees,leg,n+1,p_fee);
    END IF;
    UPDATE wallet_game_table SET last_round=p_round WHERE table_id=p_table;
    RETURN true;
END
$$;

-- Ghế chỉ nhận đúng khoản vào bàn và chỉ hoàn về chính người đã nạp.
CREATE OR REPLACE FUNCTION bzn_wallet_transfer_step(p_request uuid,p_part int,p_owner text,p_epoch bigint)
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
        AND kind IN (1,8) AND partition_id=p_part AND currency=t.currency FOR UPDATE;
    IF who.kind=8 THEN
        PERFORM FROM wallet_seat_balance s WHERE s.account_id=who.account_id AND NOT s.released
            AND s.currency=t.currency AND s.table_id%1024=p_part
            AND ((sending AND s.exit_id=p_request AND s.phase='RETURNING' AND s.cash_out=t.amount
                 AND who.available=t.amount AND t.destination_id=bzn_wallet_account_id(1,s.player_id,t.currency))
              OR (NOT sending AND s.entry_id=p_request AND s.phase='FUNDING' AND s.buy_in=t.amount
                 AND who.available=0 AND t.source_id=bzn_wallet_account_id(1,s.player_id,t.currency)));
        IF NOT FOUND THEN RAISE EXCEPTION 'invalid seat transfer'; END IF;
    END IF;
    IF sending AND who.available<t.amount THEN
        status := 'REJECTED';
    ELSE
        UPDATE account SET available=available+delta, version=version+1
            WHERE account_id=who.account_id RETURNING * INTO who;
        IF who.kind=1 THEN PERFORM bzn_wallet_emit(who); END IF;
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
