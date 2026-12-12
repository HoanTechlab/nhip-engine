CREATE OR REPLACE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                             p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    seq bigint;
BEGIN
    seq := bzn_journal_append_owned(p_room, p_epoch, p_expected_seq, p_record, p_kind, p_payload);
    -- New round bets and instant spins share the DR budget. Recovery can append their outcomes.
    IF seq IS NOT NULL AND p_kind IN (1, 13) THEN
        PERFORM bzn_dr_limit_bet();
    END IF;
    RETURN seq;
END
$$;
