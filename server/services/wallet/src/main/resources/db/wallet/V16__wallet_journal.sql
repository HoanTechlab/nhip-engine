-- ADR-0060. Chỉ tạo hạ tầng. WalletJournal.enable bật thu thay đổi trong một lần bảo trì.
-- Một lô là toàn bộ hiệu lực của một giao dịch PostgreSQL, kể cả các cập nhật gián tiếp.
CREATE TABLE wallet_log_cursor (
    name text PRIMARY KEY CHECK (name IN ('head','snapshot','projection')),
    seq bigint NOT NULL CHECK (seq >= 0),
    digest bytea NOT NULL CHECK (octet_length(digest)=32),
    snapshot_root bytea
);

CREATE TABLE wallet_log_batch (
    seq bigint PRIMARY KEY,
    previous bytea NOT NULL CHECK (octet_length(previous)=32),
    digest bytea NOT NULL CHECK (octet_length(digest)=32),
    changes jsonb NOT NULL CHECK (jsonb_typeof(changes)='array' AND jsonb_array_length(changes)>0),
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE wallet_log_snapshot (
    entity text NOT NULL, id jsonb NOT NULL, body jsonb NOT NULL,
    PRIMARY KEY(entity,id)
);
CREATE TABLE wallet_log_projection (LIKE wallet_log_snapshot INCLUDING ALL);

-- Danh sách đóng. Không sao chép quyền ghi, lease, thông tin kết nối hoặc bí mật.
CREATE FUNCTION bzn_log_entities() RETURNS text[] LANGUAGE sql IMMUTABLE AS $$
    SELECT ARRAY['account','tx_registry','action_registry','ledger_entry','aggregate_pending',
        'wallet_transfer','wallet_game_table','wallet_escrow_command','wallet_seat','wallet_table_round',
        'wallet_review_limit','wallet_review','jackpot_tier','outbox']::text[]
$$;

CREATE FUNCTION bzn_log_key(t text, v jsonb) RETURNS jsonb LANGUAGE sql IMMUTABLE STRICT AS $$
    SELECT CASE t
        WHEN 'account' THEN v->'account_id'
        WHEN 'tx_registry' THEN v->'tx_id'
        WHEN 'action_registry' THEN v->'action_id'
        WHEN 'ledger_entry' THEN jsonb_build_array(v->'tx_id',v->'entry_no')
        WHEN 'aggregate_pending' THEN jsonb_build_array(v->'tx_id',v->'entry_no')
        WHEN 'wallet_transfer' THEN v->'request_id'
        WHEN 'wallet_game_table' THEN v->'table_id'
        WHEN 'wallet_escrow_command' THEN v->'request_id'
        WHEN 'wallet_seat' THEN v->'entry_id'
        WHEN 'wallet_table_round' THEN v->'request_id'
        WHEN 'wallet_review_limit' THEN v->'currency'
        WHEN 'wallet_review' THEN v->'review_id'
        WHEN 'jackpot_tier' THEN jsonb_build_array(v->'game_id',v->'stake',v->'currency')
        WHEN 'outbox' THEN v->'event_id'
    END
$$;

CREATE FUNCTION bzn_log_hash(prev bytea, n bigint, items jsonb) RETURNS bytea
LANGUAGE sql IMMUTABLE STRICT AS $$
    SELECT sha256(prev || int8send(n) || convert_to(items::text,'UTF8'))
$$;

-- Cùng cách mã hóa ở lần chụp, lúc ghi và lúc đối soát kể cả khi phiên có múi giờ khác.
CREATE FUNCTION bzn_log_live() RETURNS TABLE(entity text,id jsonb,body jsonb)
LANGUAGE plpgsql SET timezone='UTC' SET bytea_output='hex' SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY bzn_log_entities() LOOP
        RETURN QUERY EXECUTE format('SELECT %L::text,bzn_log_key(%L,to_jsonb(r)),to_jsonb(r) FROM public.%I r',t,t,t);
    END LOOP;
END
$$;

-- Vùng ghép lô chỉ tồn tại trong giao dịch. Không dùng bảng tạm do phiên người gọi tạo.
-- Mọi dòng bị xóa trước COMMIT. Sau sự cố chỉ dùng lô đã ghi bền trong wallet_log_batch.
CREATE UNLOGGED TABLE wallet_log_buffer (
    txn xid8 NOT NULL, ordinal bigint GENERATED ALWAYS AS IDENTITY (CACHE 128),
    first_row boolean NOT NULL, item jsonb NOT NULL,
    PRIMARY KEY(txn,ordinal)
) WITH (autovacuum_vacuum_threshold=2000,autovacuum_vacuum_scale_factor=0.02);

-- Chỉ một thao tác nối đuôi sau khi đã có đủ thay đổi. Rào phân vùng của nghiệp vụ
-- còn được giữ trong giao dịch gốc. Lỗi ghi lô làm hủy cả bút toán và sự kiện.
CREATE FUNCTION bzn_log_flush() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    items jsonb;
    pos bigint;
    prev bytea;
    fingerprint bytea;
BEGIN
    IF TG_RELID<>'public.wallet_log_buffer'::regclass OR NEW.txn<>pg_current_xact_id()
       OR current_setting('synchronous_commit')<>'on' THEN
        RAISE EXCEPTION 'invalid wallet journal commit';
    END IF;
    SELECT jsonb_agg(item ORDER BY ordinal) INTO items FROM public.wallet_log_buffer WHERE txn=NEW.txn;
    IF items IS NULL THEN RAISE EXCEPTION 'empty wallet journal block'; END IF;
    SELECT seq+1,digest INTO STRICT pos,prev FROM wallet_log_cursor WHERE name='head' FOR UPDATE;
    fingerprint := bzn_log_hash(prev,pos,items);
    INSERT INTO wallet_log_batch(seq,previous,digest,changes) VALUES(pos,prev,fingerprint,items);
    UPDATE wallet_log_cursor SET seq=pos,digest=fingerprint WHERE name='head';
    DELETE FROM public.wallet_log_buffer WHERE txn=NEW.txn;
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION bzn_log_flush() FROM PUBLIC;
CREATE CONSTRAINT TRIGGER bzn_log_seal AFTER INSERT ON public.wallet_log_buffer
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.first_row) EXECUTE FUNCTION public.bzn_log_flush();

CREATE FUNCTION bzn_log_capture() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET timezone='UTC' SET bytea_output='hex' SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    t text := TG_ARGV[0];
    prior jsonb;
    following jsonb;
    k jsonb;
BEGIN
    IF current_setting('synchronous_commit')<>'on' OR current_setting('fsync')<>'on'
       OR current_setting('full_page_writes')<>'on' THEN
        RAISE EXCEPTION 'wallet journal requires durable PostgreSQL';
    END IF;
    IF TG_TABLE_SCHEMA<>'public' OR NOT (t=ANY(bzn_log_entities())) THEN
        RAISE EXCEPTION 'invalid wallet journal source';
    END IF;
    IF TG_OP <> 'INSERT' THEN prior := to_jsonb(OLD); END IF;
    IF TG_OP <> 'DELETE' THEN following := to_jsonb(NEW); END IF;
    k := bzn_log_key(t,coalesce(prior,following));
    IF k IS NULL OR (following IS NOT NULL AND k IS DISTINCT FROM bzn_log_key(t,following)) THEN
        RAISE EXCEPTION 'wallet journal key mismatch';
    END IF;
    IF NOT EXISTS (SELECT FROM pg_trigger WHERE tgrelid='public.wallet_log_buffer'::regclass
                   AND tgfoid='public.bzn_log_flush()'::regprocedure
                   AND tgenabled IN ('O','A') AND tgdeferrable AND tginitdeferred) THEN
        RAISE EXCEPTION 'wallet journal seal unavailable';
    END IF;
    INSERT INTO public.wallet_log_buffer(txn,first_row,item)
        SELECT pg_current_xact_id(),NOT EXISTS(SELECT FROM public.wallet_log_buffer WHERE txn=pg_current_xact_id()),
               jsonb_build_array(t,k,encode(sha256(convert_to(prior::text,'UTF8')),'hex'),following);
    RETURN NULL;
END
$$;

REVOKE ALL ON FUNCTION bzn_log_capture() FROM PUBLIC;

-- Chỉ phát lại vào bản đối chiếu. Kiểm dữ liệu trước thay đổi và không gọi lại nghiệp vụ tiền.
CREATE FUNCTION bzn_log_project(max_batches integer) RETURNS integer
LANGUAGE plpgsql SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    pos bigint;
    last_pos bigint;
    prev bytea;
    last_digest bytea;
    b wallet_log_batch%ROWTYPE;
    i jsonb;
    n integer := 0;
BEGIN
    IF max_batches IS NULL OR max_batches NOT BETWEEN 1 AND 1000 THEN RAISE EXCEPTION 'invalid journal limit'; END IF;
    SELECT seq,digest INTO STRICT pos,prev FROM wallet_log_cursor WHERE name='projection' FOR UPDATE;
    SELECT seq,digest INTO STRICT last_pos,last_digest FROM wallet_log_cursor WHERE name='head';
    FOR b IN SELECT * FROM wallet_log_batch WHERE seq>pos AND seq<=last_pos ORDER BY seq LIMIT max_batches LOOP
        IF b.seq<>pos+1 OR b.previous<>prev OR b.digest<>bzn_log_hash(prev,b.seq,b.changes) THEN
            RAISE EXCEPTION 'broken wallet journal at %',pos+1;
        END IF;
        FOR i IN SELECT value FROM jsonb_array_elements(b.changes) LOOP
            IF NOT (i->>0=ANY(bzn_log_entities())) OR jsonb_array_length(i)<>4 THEN
                RAISE EXCEPTION 'invalid wallet journal entity';
            END IF;
            IF i->3 <> 'null'::jsonb AND bzn_log_key(i->>0,i->3) IS DISTINCT FROM i->1 THEN
                RAISE EXCEPTION 'invalid wallet journal identity';
            END IF;
            IF i->2='null'::jsonb THEN
                IF i->3='null'::jsonb THEN RAISE EXCEPTION 'invalid wallet journal insert'; END IF;
                INSERT INTO wallet_log_projection(entity,id,body) VALUES(i->>0,i->1,i->3);
            ELSIF i->3='null'::jsonb THEN
                DELETE FROM wallet_log_projection WHERE entity=i->>0 AND id=i->1
                  AND sha256(convert_to(body::text,'UTF8'))=decode(i->>2,'hex');
            ELSE
                UPDATE wallet_log_projection SET body=i->3 WHERE entity=i->>0 AND id=i->1
                  AND sha256(convert_to(body::text,'UTF8'))=decode(i->>2,'hex');
            END IF;
            IF NOT FOUND THEN RAISE EXCEPTION 'wallet journal preimage mismatch at %',b.seq; END IF;
        END LOOP;
        pos := b.seq;
        prev := b.digest;
        n := n+1;
    END LOOP;
    IF pos>last_pos OR (n<max_batches AND pos<last_pos) OR (pos=last_pos AND prev<>last_digest) THEN
        RAISE EXCEPTION 'inconsistent wallet journal head';
    END IF;
    IF n>0 THEN UPDATE wallet_log_cursor SET seq=pos,digest=prev WHERE name='projection'; END IF;
    RETURN n;
END
$$;

-- Kiểm số tiền độc lập với việc so hai bản ghi. Chỉ dùng khi toàn bộ lịch sử còn trực tuyến.
CREATE FUNCTION bzn_log_unbalanced() RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT FROM wallet_transfer_audit WHERE clearing<>in_transit)
    OR EXISTS (
        SELECT FROM account a
        LEFT JOIN (SELECT account_id,sum(amount) amount FROM ledger_entry GROUP BY account_id) l USING(account_id)
        LEFT JOIN (SELECT account_id,sum(amount) amount FROM aggregate_pending GROUP BY account_id) p USING(account_id)
        LEFT JOIN (SELECT debit_account,sum(amount) amount FROM tx_registry WHERE state=1 GROUP BY debit_account) h
            ON h.debit_account=a.account_id
        WHERE a.available::numeric+a.held+coalesce(p.amount,0)<>coalesce(l.amount,0)
            OR a.held<>coalesce(h.amount,0) OR (a.kind IN (1,8) AND a.available<0)
    ) OR EXISTS (
        SELECT FROM ledger_entry GROUP BY tx_id,currency HAVING sum(amount)<>0 OR count(*)<2
    ) OR EXISTS (
        SELECT FROM ledger_entry e LEFT JOIN account a USING(account_id) LEFT JOIN tx_registry t USING(tx_id)
        WHERE a.currency IS DISTINCT FROM e.currency OR t.currency IS DISTINCT FROM e.currency
           OR t.state IS NULL OR t.state NOT IN (2,7)
    ) OR EXISTS (
        SELECT FROM tx_registry t WHERE state IN (2,7) AND NOT EXISTS
            (SELECT FROM ledger_entry e WHERE e.tx_id=t.tx_id)
    ) OR EXISTS (
        SELECT FROM aggregate_pending p LEFT JOIN ledger_entry e USING(tx_id,entry_no)
        WHERE p.account_id IS DISTINCT FROM e.account_id OR p.amount IS DISTINCT FROM e.amount
    ) OR EXISTS (
        SELECT FROM aggregate_pending GROUP BY tx_id,entry_no HAVING count(*)<>1
    )
$$;

-- Cả các lô đã phát lại đều phải còn nguyên khi tạo mốc mới. Không tự dọn lịch sử.
CREATE FUNCTION bzn_log_chain_valid() RETURNS boolean LANGUAGE sql STABLE AS $$
    WITH chain AS (
        SELECT seq,previous,digest,changes,
               lag(digest,1,sha256('bzn-wallet-log-v1'::bytea)) OVER (ORDER BY seq) AS predecessor,
               row_number() OVER (ORDER BY seq) AS position
        FROM wallet_log_batch
    )
    SELECT NOT EXISTS (SELECT FROM chain WHERE seq<>position OR previous<>predecessor
                OR digest<>bzn_log_hash(previous,seq,changes))
        AND NOT EXISTS (SELECT FROM wallet_log_cursor c
                        WHERE c.digest IS DISTINCT FROM CASE WHEN c.seq=0 THEN sha256('bzn-wallet-log-v1'::bytea)
                            ELSE (SELECT b.digest FROM wallet_log_batch b WHERE b.seq=c.seq) END)
        AND (SELECT seq FROM wallet_log_cursor WHERE name='head')=
            (SELECT coalesce(max(seq),0) FROM wallet_log_batch)
$$;

-- Bật chủ động một lần khi các tiến trình ghi đã xả xong. Cả ảnh đầu và trigger cùng có hiệu lực khi commit.
CREATE FUNCTION bzn_log_enable() RETURNS void LANGUAGE plpgsql SET search_path=pg_catalog,public,pg_temp AS $$
DECLARE
    t text;
BEGIN
    IF current_setting('fsync')<>'on' OR current_setting('synchronous_commit')<>'on'
       OR current_setting('full_page_writes')<>'on' THEN
        RAISE EXCEPTION 'wallet journal requires durable PostgreSQL';
    END IF;
    IF EXISTS(SELECT FROM wallet_log_cursor) OR EXISTS(SELECT FROM wallet_log_batch) THEN
        RAISE EXCEPTION 'wallet journal already initialized';
    END IF;
    FOREACH t IN ARRAY bzn_log_entities() LOOP
        EXECUTE format('CREATE TRIGGER bzn_wallet_capture AFTER INSERT OR UPDATE OR DELETE ON public.%I
            FOR EACH ROW EXECUTE FUNCTION public.bzn_log_capture(%L)',t,t);
    END LOOP;
    IF bzn_log_unbalanced() THEN RAISE EXCEPTION 'wallet ledger is not balanced'; END IF;
    INSERT INTO wallet_log_snapshot SELECT * FROM bzn_log_live();
    INSERT INTO wallet_log_projection SELECT * FROM wallet_log_snapshot;
    INSERT INTO wallet_log_cursor(name,seq,digest)
        SELECT name,0,sha256('bzn-wallet-log-v1'::bytea) FROM unnest(ARRAY['head','projection','snapshot']) name;
END
$$;
