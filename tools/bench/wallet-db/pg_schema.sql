CREATE TABLE account (
  user_id BIGINT PRIMARY KEY, balance BIGINT NOT NULL, version BIGINT NOT NULL
) WITH (fillfactor = 80);
CREATE TABLE wallet_tx (
  tx_id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, kind SMALLINT NOT NULL,
  bet BIGINT NOT NULL, win BIGINT NOT NULL, status SMALLINT NOT NULL,
  balance_after BIGINT NULL, version BIGINT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
) WITH (fillfactor = 90);
CREATE TABLE ledger_entry (
  id BIGSERIAL PRIMARY KEY, tx_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
  amount BIGINT NOT NULL, balance_after BIGINT NOT NULL, version BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_ledger_user ON ledger_entry (user_id, id);
CREATE TABLE outbox (
  id BIGSERIAL PRIMARY KEY, user_id BIGINT NOT NULL, balance BIGINT NOT NULL, version BIGINT NOT NULL
);
CREATE SEQUENCE tx_seq;
INSERT INTO account SELECT g, 1000000000000, 0 FROM generate_series(1, 100000) g;
VACUUM ANALYZE account;

-- Same operation; PostgreSQL can use UPDATE ... RETURNING (one statement fewer than MySQL)
CREATE FUNCTION bet_win(p_tx BIGINT, p_user BIGINT, p_bet BIGINT, p_win BIGINT) RETURNS BIGINT
LANGUAGE plpgsql AS $$
DECLARE v_bal BIGINT; v_ver BIGINT;
BEGIN
  INSERT INTO wallet_tx (tx_id, user_id, kind, bet, win, status) VALUES (p_tx, p_user, 1, p_bet, p_win, 0)
    ON CONFLICT (tx_id) DO NOTHING;
  IF NOT FOUND THEN RETURN -1; END IF;
  UPDATE account SET balance = balance - p_bet + p_win, version = version + 1
    WHERE user_id = p_user AND balance >= p_bet
    RETURNING balance, version INTO v_bal, v_ver;
  IF NOT FOUND THEN
    UPDATE wallet_tx SET status = 2 WHERE tx_id = p_tx;
    RETURN -2;
  END IF;
  INSERT INTO ledger_entry (tx_id, user_id, amount, balance_after, version) VALUES (p_tx, p_user, p_win - p_bet, v_bal, v_ver);
  INSERT INTO outbox (user_id, balance, version) VALUES (p_user, v_bal, v_ver);
  UPDATE wallet_tx SET status = 1, balance_after = v_bal, version = v_ver WHERE tx_id = p_tx;
  RETURN v_bal;
END $$;
