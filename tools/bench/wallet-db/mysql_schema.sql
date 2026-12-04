CREATE DATABASE IF NOT EXISTS w;
USE w;
CREATE TABLE account (
  user_id BIGINT PRIMARY KEY, balance BIGINT NOT NULL, version BIGINT NOT NULL
) ENGINE=InnoDB;
CREATE TABLE wallet_tx (
  tx_id BIGINT UNSIGNED PRIMARY KEY, user_id BIGINT NOT NULL, kind TINYINT NOT NULL,
  bet BIGINT NOT NULL, win BIGINT NOT NULL, status TINYINT NOT NULL,
  balance_after BIGINT NULL, version BIGINT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB;
CREATE TABLE ledger_entry (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tx_id BIGINT UNSIGNED NOT NULL, user_id BIGINT NOT NULL,
  amount BIGINT NOT NULL, balance_after BIGINT NOT NULL, version BIGINT NOT NULL,
  created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  KEY ix_user (user_id, id)
) ENGINE=InnoDB;
CREATE TABLE outbox (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, balance BIGINT NOT NULL, version BIGINT NOT NULL
) ENGINE=InnoDB;

SET SESSION cte_max_recursion_depth = 200000;
INSERT INTO account
  WITH RECURSIVE s(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM s WHERE n < 100000)
  SELECT n, 1000000000000, 0 FROM s;

DELIMITER $$
-- One wallet operation = one InnoDB transaction (idempotent insert, row lock, balance+version, ledger, outbox)
CREATE PROCEDURE bet_win(IN p_tx BIGINT UNSIGNED, IN p_user BIGINT, IN p_bet BIGINT, IN p_win BIGINT)
BEGIN
  DECLARE v_bal BIGINT;
  DECLARE v_ver BIGINT;
  DECLARE dup INT DEFAULT 0;
  DECLARE CONTINUE HANDLER FOR 1062 SET dup = 1;
  START TRANSACTION;
  INSERT INTO wallet_tx (tx_id, user_id, kind, bet, win, status) VALUES (p_tx, p_user, 1, p_bet, p_win, 0);
  IF dup = 1 THEN
    ROLLBACK;
  ELSE
    SELECT balance, version INTO v_bal, v_ver FROM account WHERE user_id = p_user FOR UPDATE;
    IF v_bal < p_bet THEN
      UPDATE wallet_tx SET status = 2 WHERE tx_id = p_tx;
      COMMIT;
    ELSE
      SET v_bal = v_bal - p_bet + p_win;
      SET v_ver = v_ver + 1;
      UPDATE account SET balance = v_bal, version = v_ver WHERE user_id = p_user;
      INSERT INTO ledger_entry (tx_id, user_id, amount, balance_after, version) VALUES (p_tx, p_user, p_win - p_bet, v_bal, v_ver);
      INSERT INTO outbox (user_id, balance, version) VALUES (p_user, v_bal, v_ver);
      UPDATE wallet_tx SET status = 1, balance_after = v_bal, version = v_ver WHERE tx_id = p_tx;
      COMMIT;
    END IF;
  END IF;
END$$
CREATE PROCEDURE spin(IN p_users INT)
BEGIN
  CALL bet_win(UUID_SHORT(), 1 + FLOOR(RAND() * p_users), 1000, IF(RAND() < 0.4, 2000, 0));
END$$
DELIMITER ;
