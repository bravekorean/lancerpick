-- bulk-wallet-topups-seed.sql 로 넣은 행만 지운다. 격리 테스트 DB 전용.
DROP PROCEDURE IF EXISTS bulk_cleanup;
DELIMITER //
CREATE PROCEDURE bulk_cleanup()
BEGIN
  IF DATABASE() NOT IN ('lancerpick_test', 'lancerpick_ci') THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'bulk cleanup runs only on lancerpick_test or lancerpick_ci';
  END IF;
  REPEAT
    DELETE FROM wallet_entries WHERE member_id BETWEEN 90000001 AND 90100000 LIMIT 100000;
  UNTIL ROW_COUNT() = 0 END REPEAT;
  REPEAT
    DELETE FROM wallet_topups WHERE member_id BETWEEN 90000001 AND 90100000 LIMIT 100000;
  UNTIL ROW_COUNT() = 0 END REPEAT;
  DELETE FROM wallets WHERE member_id BETWEEN 90000001 AND 90100000;
  DELETE FROM members WHERE id BETWEEN 90000001 AND 90100000;
END //
DELIMITER ;
CALL bulk_cleanup();
DROP PROCEDURE bulk_cleanup;
DROP TABLE IF EXISTS bulk_seq;
DROP TABLE IF EXISTS bulk_digits;
DROP TABLE IF EXISTS bulk_running;
ANALYZE TABLE members, wallets, wallet_topups, wallet_entries;
