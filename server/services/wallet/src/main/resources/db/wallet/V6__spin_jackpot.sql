-- Serialize each withdrawal on the pot account row. The aggregate applier can add
-- pending contributions after this transaction. Pay only the applied balance.
CREATE FUNCTION bzn_wallet_spin_jackpot(p_action uuid, p_tx uuid, p_player uuid, p_house uuid, p_pot uuid,
                                        p_bet bigint, p_win bigint, p_contribution bigint, p_hash bytea)
    RETURNS TABLE (result smallint, state smallint, available bigint, held bigint, version bigint,
                   epoch bigint, currency smallint, jackpot bigint)
LANGUAGE plpgsql AS $$
DECLARE
    balance bigint;
    prize bigint;
    previous_award boolean;
    reply record;
BEGIN
    SELECT a.available INTO balance FROM account a WHERE a.account_id = p_pot AND a.kind = 3 AND a.aggregate FOR UPDATE;
    IF NOT FOUND THEN
        RETURN QUERY SELECT 8::smallint, NULL::smallint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint,
                            NULL::smallint, 0::bigint;
        RETURN;
    END IF;
    SELECT l.amount INTO prize FROM ledger_entry l WHERE l.tx_id = p_tx AND l.entry_no = 4 AND l.account_id = p_house;
    previous_award := FOUND;
    IF NOT previous_award THEN
        prize := greatest(balance, 0);
    END IF;

    SELECT * INTO reply FROM bzn_wallet_spin(p_action, p_tx, p_player, p_house, p_pot, p_bet, p_win + prize,
                                            p_contribution, p_hash);
    IF reply.result = 0 THEN
        IF prize > 0 THEN
            UPDATE account a SET available = a.available - prize, version = a.version + 1 WHERE a.account_id = p_pot;
            -- The underlying spin included this amount in the player credit and the house debit.
            -- Reverse the house portion against the pot in the same wallet transaction.
            INSERT INTO ledger_entry (tx_id, entry_no, account_id, currency, amount)
            VALUES (p_tx, 4, p_house, reply.currency, prize), (p_tx, 5, p_pot, reply.currency, -prize);
            INSERT INTO aggregate_pending (account_id, tx_id, entry_no, amount) VALUES (p_house, p_tx, 4, prize);
        END IF;
    ELSIF reply.result <> 1 OR NOT previous_award THEN
        prize := 0;
    END IF;
    RETURN QUERY SELECT reply.result, reply.state, reply.available, reply.held, reply.version, reply.epoch,
                        reply.currency, prize;
END
$$;
