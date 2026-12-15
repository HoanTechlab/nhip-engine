-- Tách phép nối có biểu thức tính mã hũ thành các tra cứu theo khóa.
CREATE INDEX jackpot_tier_house_stake ON jackpot_tier(house_account,stake) INCLUDE(pot_account);

-- STABLE dùng cùng ảnh dữ liệu cho mọi bước trong một lệnh.
CREATE OR REPLACE FUNCTION bzn_wallet_target_pot(p_player uuid,p_house uuid,p_hint uuid,p_bet bigint)
RETURNS uuid LANGUAGE plpgsql STABLE AS $$
DECLARE
    game bigint;
    cur smallint;
    common_pot uuid;
    selected uuid;
BEGIN
    IF p_hint IS NULL THEN RETURN NULL; END IF;
    SELECT owner_ref::bigint,currency INTO game,cur FROM account
        WHERE account_id=p_house AND kind=2 AND aggregate;
    IF NOT FOUND THEN RETURN NULL; END IF;
    PERFORM FROM account WHERE account_id=p_player AND kind=1 AND currency=cur;
    IF NOT FOUND THEN RETURN NULL; END IF;

    common_pot := bzn_wallet_account_id(3,game,cur);
    SELECT pot_account INTO selected FROM jackpot_tier
        WHERE house_account=p_house AND stake=p_bet;
    IF NOT FOUND THEN
        -- Không dùng chung hũ đã dành riêng cho một trò hoặc mức khác.
        IF p_hint<>common_pot OR EXISTS(SELECT FROM jackpot_tier WHERE pot_account=common_pot) THEN
            RETURN NULL;
        END IF;
        selected := common_pot;
    ELSIF p_hint<>common_pot AND p_hint<>selected THEN
        RETURN NULL;
    END IF;
    RETURN (SELECT account_id FROM account
             WHERE account_id=selected AND currency=cur AND kind=3 AND aggregate);
END
$$;
