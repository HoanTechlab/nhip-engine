CREATE TABLE dr_heartbeat (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    written_at timestamptz NOT NULL,
    timeline integer NOT NULL
);

-- The operator enables the gate by setting the budget. No row keeps the default behavior.
CREATE TABLE dr_admission (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    reduced_bets_per_second integer NOT NULL CHECK (reduced_bets_per_second > 0),
    approved boolean NOT NULL DEFAULT false,
    observed_at timestamptz,
    replayed_at timestamptz,
    replayed_timeline integer,
    healthy_since timestamptz
);

CREATE TABLE dr_admission_budget (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    second_started_at timestamptz NOT NULL,
    used integer NOT NULL
);

CREATE FUNCTION bzn_dr_tick() RETURNS TABLE (written_at timestamptz, timeline integer)
LANGUAGE sql AS $$
    INSERT INTO dr_heartbeat AS h (singleton, written_at, timeline)
    SELECT true, clock_timestamp(), timeline_id FROM pg_control_checkpoint()
    ON CONFLICT (singleton) DO UPDATE SET written_at = excluded.written_at, timeline = excluded.timeline
    RETURNING h.written_at, h.timeline
$$;

CREATE FUNCTION bzn_dr_observe(p_observed timestamptz, p_replayed timestamptz, p_timeline integer) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    ts timestamptz := clock_timestamp();
    current_timeline integer := (SELECT timeline_id FROM pg_control_checkpoint());
    valid_sample boolean;
    healthy_sample boolean;
BEGIN
    valid_sample := coalesce(p_observed BETWEEN ts - interval '3 seconds' AND ts
        AND p_replayed <= ts AND p_timeline = current_timeline, false);
    healthy_sample := valid_sample AND p_replayed >= ts - interval '5 seconds';
    UPDATE dr_admission
       SET observed_at = p_observed,
           replayed_at = CASE WHEN valid_sample THEN p_replayed END,
           replayed_timeline = CASE WHEN valid_sample THEN p_timeline END,
           approved = approved AND valid_sample AND p_replayed >= ts - interval '30 seconds'
                        AND coalesce(observed_at >= p_observed - interval '3 seconds'
                            AND replayed_at >= p_observed - interval '30 seconds'
                            AND replayed_timeline = current_timeline, false),
           healthy_since = CASE WHEN healthy_sample THEN
               CASE WHEN observed_at >= p_observed - interval '3 seconds' AND replayed_timeline = current_timeline
                    THEN coalesce(healthy_since, ts)
                    ELSE ts END
               END
     WHERE observed_at IS NULL OR observed_at < p_observed;
END
$$;

CREATE FUNCTION bzn_dr_admission_state() RETURNS text
LANGUAGE plpgsql AS $$
DECLARE
    gate dr_admission%ROWTYPE;
    ts timestamptz := clock_timestamp();
BEGIN
    SELECT * INTO gate FROM dr_admission;
    IF NOT FOUND THEN
        RETURN 'disabled';
    END IF;
    IF NOT gate.approved OR gate.observed_at IS NULL
       OR gate.observed_at NOT BETWEEN ts - interval '3 seconds' AND ts
       OR gate.replayed_at IS NULL OR gate.replayed_at NOT BETWEEN ts - interval '30 seconds' AND ts
       OR gate.replayed_timeline IS DISTINCT FROM (SELECT timeline_id FROM pg_control_checkpoint()) THEN
        RETURN 'blocked';
    END IF;
    IF gate.replayed_at < ts - interval '5 seconds' THEN
        RETURN 'limited';
    END IF;
    RETURN 'open';
END
$$;

CREATE FUNCTION bzn_dr_approve() RETURNS boolean
LANGUAGE plpgsql AS $$
DECLARE
    ts timestamptz := clock_timestamp();
BEGIN
    UPDATE dr_admission SET approved = true
     WHERE healthy_since <= ts - interval '3 seconds'
       AND observed_at BETWEEN ts - interval '3 seconds' AND ts
       AND replayed_at BETWEEN ts - interval '5 seconds' AND ts
       AND replayed_timeline = (SELECT timeline_id FROM pg_control_checkpoint());
    RETURN FOUND;
END
$$;

CREATE FUNCTION bzn_dr_limit_bet() RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    mode text := bzn_dr_admission_state();
    second_now timestamptz := date_trunc('second', clock_timestamp());
    budget integer;
BEGIN
    IF mode = 'blocked' THEN
        RAISE SQLSTATE 'BZ001' USING MESSAGE = 'DR replication evidence missing or too old';
    END IF;
    IF mode = 'limited' THEN
        SELECT reduced_bets_per_second INTO budget FROM dr_admission;
        INSERT INTO dr_admission_budget AS b (singleton, second_started_at, used)
        VALUES (true, second_now, 1)
        ON CONFLICT (singleton) DO UPDATE SET
            second_started_at = greatest(b.second_started_at, excluded.second_started_at),
            used = CASE WHEN b.second_started_at < excluded.second_started_at THEN 1 ELSE b.used + 1 END
        WHERE b.second_started_at < excluded.second_started_at OR b.used < budget;
        IF NOT FOUND THEN
            RAISE SQLSTATE 'BZ002' USING MESSAGE = 'DR replication budget exhausted';
        END IF;
    END IF;
END
$$;

ALTER FUNCTION bzn_journal_append(bigint, bigint, bigint, uuid, smallint, bytea)
    RENAME TO bzn_journal_append_owned;

CREATE FUNCTION bzn_journal_append(p_room bigint, p_epoch bigint, p_expected_seq bigint, p_record uuid,
                                   p_kind smallint, p_payload bytea) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    seq bigint;
BEGIN
    seq := bzn_journal_append_owned(p_room, p_epoch, p_expected_seq, p_record, p_kind, p_payload);
    -- BET_INTENT is the only entry that opens a new hold. Replays and settlement continue.
    IF seq IS NOT NULL AND p_kind = 1 THEN
        PERFORM bzn_dr_limit_bet();
    END IF;
    RETURN seq;
END
$$;
