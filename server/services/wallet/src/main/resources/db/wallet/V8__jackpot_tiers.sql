-- Hũ riêng theo trò, mức và tiền. Trò không khai báo mức dùng hũ chung cùng mã trò.
CREATE TABLE jackpot_tier (
    game_id bigint NOT NULL CHECK(game_id>0),
    stake bigint NOT NULL CHECK(stake>0),
    currency smallint NOT NULL CHECK(currency>0),
    pot_id bigint NOT NULL CHECK(pot_id>0 AND pot_id<>game_id),
    pot_account uuid NOT NULL UNIQUE REFERENCES account(account_id),
    house_account uuid NOT NULL REFERENCES account(account_id),
    PRIMARY KEY (game_id,stake,currency),
    UNIQUE(pot_id,currency),
    CHECK (pot_account=bzn_wallet_account_id(3,pot_id,currency)),
    CHECK (house_account=bzn_wallet_account_id(2,game_id,currency))
);

-- Đăng ký trong bảo trì, trước khi nhận lượt. Không đổi nghĩa một tài khoản đã tồn tại.
CREATE FUNCTION bzn_wallet_open_tier(p_game bigint,p_stake bigint,p_currency int,p_pot bigint)
RETURNS uuid LANGUAGE plpgsql AS $$
DECLARE
    pot uuid := bzn_wallet_account_id(3,p_pot,p_currency);
    house uuid := bzn_wallet_account_id(2,p_game,p_currency);
BEGIN
    LOCK TABLE jackpot_tier IN SHARE ROW EXCLUSIVE MODE;
    IF EXISTS (SELECT FROM jackpot_tier WHERE pot_account=pot AND house_account=house AND stake=p_stake) THEN
        RETURN pot;
    END IF;
    IF NOT EXISTS (SELECT FROM account WHERE account_id=house AND kind=2 AND aggregate) THEN
        RAISE EXCEPTION 'missing source account';
    END IF;
    INSERT INTO account(account_id,kind,owner_ref,currency,partition_id,aggregate,allow_negative)
        VALUES(pot,3,p_pot::text,p_currency,(p_pot%1024)::int,true,false);
    INSERT INTO jackpot_tier(game_id,stake,currency,pot_id,pot_account,house_account)
        VALUES (p_game,p_stake,p_currency,p_pot,pot,house);
    RETURN pot;
END
$$;

CREATE VIEW wallet_jackpot_balance AS
SELECT coalesce(t.game_id,p.owner_ref::bigint) AS game_id,coalesce(t.stake,0) AS stake,
       p.owner_ref::bigint AS pot_id,p.currency,p.available,p.epoch,p.version
  FROM account p LEFT JOIN jackpot_tier t ON t.pot_account=p.account_id
 WHERE p.kind=3 AND p.aggregate AND p.available>=0;

CREATE FUNCTION bzn_wallet_target_pot(p_player uuid,p_house uuid,p_hint uuid,p_bet bigint)
RETURNS uuid LANGUAGE sql STABLE AS $$
    SELECT p.account_id
      FROM account h JOIN account u ON u.account_id=p_player AND u.kind=1 AND u.currency=h.currency
      LEFT JOIN jackpot_tier t ON t.house_account=h.account_id AND t.stake=p_bet
      JOIN account p ON p.account_id=coalesce(t.pot_account,bzn_wallet_account_id(3,h.owner_ref::bigint,h.currency))
                     AND p.currency=h.currency AND p.kind=3 AND p.aggregate
     WHERE h.account_id=p_house AND h.kind=2 AND h.aggregate
       AND p_hint IN (bzn_wallet_account_id(3,h.owner_ref::bigint,h.currency),t.pot_account)
       AND (t.pot_account IS NOT NULL OR NOT EXISTS(SELECT FROM jackpot_tier j WHERE j.pot_account=p.account_id))
$$;

ALTER FUNCTION bzn_wallet_spin(uuid,uuid,uuid,uuid,uuid,bigint,bigint,bigint,bytea) RENAME TO bzn_wallet_post_spin;
CREATE FUNCTION bzn_wallet_spin(p_action uuid,p_tx uuid,p_player uuid,p_house uuid,p_pot uuid,p_bet bigint,
                                p_win bigint,p_contribution bigint,p_hash bytea)
RETURNS TABLE(result smallint,state smallint,available bigint,held bigint,version bigint,epoch bigint,currency smallint)
LANGUAGE plpgsql AS $$
BEGIN
    IF p_contribution>0 THEN
        p_pot := bzn_wallet_target_pot(p_player,p_house,p_pot,p_bet);
        IF p_pot IS NULL THEN
            RETURN QUERY SELECT 8::smallint,NULL::smallint,NULL::bigint,NULL::bigint,NULL::bigint,NULL::bigint,NULL::smallint;
            RETURN;
        END IF;
    END IF;
    RETURN QUERY SELECT * FROM bzn_wallet_post_spin(p_action,p_tx,p_player,p_house,p_pot,p_bet,p_win,p_contribution,p_hash);
END
$$;

ALTER FUNCTION bzn_wallet_spin_jackpot(uuid,uuid,uuid,uuid,uuid,bigint,bigint,bigint,bytea)
    RENAME TO bzn_wallet_award_spin;
CREATE FUNCTION bzn_wallet_spin_jackpot(p_action uuid,p_tx uuid,p_player uuid,p_house uuid,p_pot uuid,p_bet bigint,
                                        p_win bigint,p_contribution bigint,p_hash bytea)
RETURNS TABLE(result smallint,state smallint,available bigint,held bigint,version bigint,epoch bigint,
              currency smallint,jackpot bigint)
LANGUAGE plpgsql AS $$
BEGIN
    p_pot := bzn_wallet_target_pot(p_player,p_house,p_pot,p_bet);
    IF p_pot IS NULL THEN
        RETURN QUERY SELECT 8::smallint,NULL::smallint,NULL::bigint,NULL::bigint,NULL::bigint,NULL::bigint,
                            NULL::smallint,0::bigint;
        RETURN;
    END IF;
    RETURN QUERY SELECT * FROM bzn_wallet_award_spin(p_action,p_tx,p_player,p_house,p_pot,p_bet,p_win,p_contribution,p_hash);
END
$$;

-- Một ví trong vùng lấy mẫu. Nếu ví vừa nhận lượt bị ngắt thì nhịp sau được giành lại.
CREATE TABLE jackpot_sample (
    region text PRIMARY KEY,
    sampled_at timestamptz NOT NULL
);

-- Lệnh cộng tiền không được rút từ hũ, kể cả khi tài khoản có đủ số đã áp dụng.
ALTER FUNCTION bzn_wallet_credit(uuid,uuid,uuid,bigint,bytea) RENAME TO bzn_wallet_post_credit;
CREATE FUNCTION bzn_wallet_credit(p_tx uuid,p_debit uuid,p_credit uuid,p_amount bigint,p_hash bytea)
RETURNS TABLE(result smallint,state smallint,available bigint,held bigint,version bigint,epoch bigint,currency smallint)
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT FROM account d JOIN account u ON d.currency=u.currency
                    WHERE d.account_id=p_debit AND d.kind IN (2,6) AND d.aggregate
                      AND u.account_id=p_credit AND u.kind=1) THEN
        RETURN QUERY SELECT 8::smallint,NULL::smallint,NULL::bigint,NULL::bigint,NULL::bigint,NULL::bigint,NULL::smallint;
        RETURN;
    END IF;
    RETURN QUERY SELECT * FROM bzn_wallet_post_credit(p_tx,p_debit,p_credit,p_amount,p_hash);
END
$$;
