-- Several room replicas may run maintenance as they start. One may create partitions at a time.
CREATE FUNCTION bzn_journal_maintain() RETURNS integer
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('bzn-journal-partitions', 0));
    RETURN bzn_journal_ensure_partitions(bzn_utc_today() - 1, 9);
END
$$;
