-- bulk-wallet-topups-seed.sql 로 넣은 행만 지운다. 격리 테스트 DB 전용.
-- 안전장치: 아래 문장은 DB 이름을 검사하기 전에 아무것도 만들거나 지우지 않는다.
-- 허용 DB가 아니면 하위 쿼리가 2행을 돌려 ERROR 1242로 멈춘다. mysql 클라이언트는 --force 없이
-- 실행하면 첫 오류에서 중단하므로 뒤의 DROP/CREATE는 실행되지 않는다(--force로 실행하지 않는다).
DO (SELECT 1 FROM (SELECT 1 UNION ALL SELECT 2) AS bulk_cleanup_requires_lancerpick_test_or_ci
    WHERE COALESCE(DATABASE(), '') NOT IN ('lancerpick_test', 'lancerpick_ci'));
DROP PROCEDURE IF EXISTS bulk_cleanup;
DELIMITER //
CREATE PROCEDURE bulk_cleanup()
BEGIN
  -- 프로시저 안에서도 한 번 더 확인한다(파일 앞부분만 잘라 실행하는 경우 대비).
  IF COALESCE(DATABASE(), '') NOT IN ('lancerpick_test', 'lancerpick_ci') THEN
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
