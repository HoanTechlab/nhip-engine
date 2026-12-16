-- Một lần gửi, một giao dịch. Giữ nguyên kiểm tra quyền và hạn mức của từng bản ghi.
CREATE OR REPLACE FUNCTION bzn_journal_batch(p_room bigint,p_epoch bigint,p_start bigint,
                                  p_kind smallint,p_ids uuid[],p_payloads bytea[]) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    next_seq bigint := p_start;
BEGIN
    IF cardinality(p_ids) NOT BETWEEN 2 AND 64 OR cardinality(p_ids) IS DISTINCT FROM cardinality(p_payloads)
       OR p_kind IS NULL OR p_kind NOT IN (1,2,3,6,8,10,13,14) OR p_ids IS NULL
       OR array_ndims(p_ids)<>1 OR array_ndims(p_payloads)<>1
       OR array_lower(p_ids,1)<>1 OR array_lower(p_payloads,1)<>1 THEN
        RAISE EXCEPTION 'invalid journal batch';
    END IF;
    FOR i IN 1..cardinality(p_ids) LOOP
        IF p_ids[i] IS NULL OR p_payloads[i] IS NULL THEN
            RAISE EXCEPTION 'missing journal record';
        END IF;
        next_seq := bzn_journal_append(p_room,p_epoch,next_seq,p_ids[i],p_kind,p_payloads[i]);
        IF next_seq IS NULL THEN
            RAISE SQLSTATE 'BZ003' USING MESSAGE = 'lost journal ownership or sequence';
        END IF;
    END LOOP;
    RETURN next_seq;
END
$$;
