-- 충전·지갑 100만 건 대량 실험용 더미 데이터 (2026-11-29).
-- 대상: 격리 테스트 DB(lancerpick_test, lancerpick_ci)만. 개발·운영 DB에서 실행하지 않는다.
-- 실행 DDL이 아니다. Flyway 스키마(V1~V14)가 적용된 DB에 데이터만 넣는다.
-- 정리: bulk-wallet-topups-cleanup.sql
-- 실행: 저장소 루트의 PowerShell에서 docs/change-history.md#bulk-topup-1m 의 재실행 절차를 따른다.
--
-- 데이터 분포 (결과 해석의 전제이므로 바꾸면 docs/change-history.md#bulk-topup-1m 도 갱신한다)
-- - 회원·지갑 100,000개: id 90,000,001 ~ 90,100,000 (테스트 픽스처 범위 4,800,000대와 분리)
-- - wallet_topups 1,000,000건: 2025-11-06 ~ 2026-11-05 (1년) 동안 id 순서대로 약 31.5초 간격
--   - 상태: COMPLETED 97.0%, FAILED 2.5%, READY 0.4%, UNKNOWN 0.1%
--   - UNKNOWN 1,000건은 recovery_attempt_count=8(기본 max-attempts 소진)인 관리자 확인 대기 건이다.
--     자동 복구 후보가 아니지만 복구 후보 조회와 같은 상태 값을 가진다.
--   - 회원 분포: 5%(50,000건)는 대량 충전 회원 90,000,001 한 명, 나머지는 99,999명에게 고르게(평균 약 9.5건)
--   - 금액: 10,000 / 30,000 / 50,000 / 100,000원 순환
-- - wallet_entries 약 1,070,000건: 회원별 INITIAL_GRANT 1건 + COMPLETED 충전마다 TOPUP 1건
--   balance_after는 회원별 누적 합계, wallets.balance는 마지막 잔액과 같다.
-- 자동 복구 후보(PROCESSING/UNKNOWN 중 시도 횟수 미소진)는 넣지 않는다. 벤치마크가 직접 만든다.

-- 안전장치: 아래 문장은 DB 이름을 검사하기 전에 아무것도 만들거나 지우지 않는다.
-- 이름은 바이트 단위로 비교한다. 기본 콜레이션은 대소문자를 구분하지 않아 LANCERPICK_TEST 같은
-- 별개의 DB(대소문자 구분 파일 시스템)가 허용 목록을 통과했다(Codex 3차 재검증).
-- 허용 DB가 아니면 하위 쿼리가 2행을 돌려 ERROR 1242로 멈춘다. mysql 클라이언트는 --force 없이
-- 실행하면 첫 오류에서 중단하므로 뒤의 DROP/CREATE는 실행되지 않는다(--force로 실행하지 않는다).
DO (SELECT 1 FROM (SELECT 1 UNION ALL SELECT 2) AS bulk_seed_requires_lancerpick_test_or_ci
    WHERE CAST(COALESCE(DATABASE(), '') AS BINARY) NOT IN (CAST('lancerpick_test' AS BINARY), CAST('lancerpick_ci' AS BINARY)));
-- 이미 적재된 대량 행이 있으면 같은 방식으로 멈춘다. 먼저 bulk-wallet-topups-cleanup.sql을 실행한다.
DO (SELECT 1 FROM (SELECT 1 UNION ALL SELECT 2) AS bulk_seed_rows_already_exist_run_cleanup_first
    WHERE EXISTS (SELECT 1 FROM members WHERE id BETWEEN 90000001 AND 90100000));

SET @base := TIMESTAMP('2025-11-06 00:00:00');
SET @topup_offset := (SELECT COALESCE(MAX(id), 0) FROM wallet_topups);

DROP TABLE IF EXISTS bulk_digits;
CREATE TABLE bulk_digits (d INT PRIMARY KEY) ENGINE=InnoDB;
INSERT INTO bulk_digits VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9);
DROP TABLE IF EXISTS bulk_seq;
CREATE TABLE bulk_seq (n INT PRIMARY KEY) ENGINE=InnoDB;
INSERT INTO bulk_seq
SELECT a.d + b.d * 10 + c.d * 100 + e.d * 1000 + f.d * 10000 + g.d * 100000 + 1
FROM bulk_digits a, bulk_digits b, bulk_digits c, bulk_digits e, bulk_digits f, bulk_digits g;

-- 회원·지갑 (잔액은 원장 생성 뒤 맞춘다)
INSERT INTO members (id, email, password_hash, display_name, role, created_at, updated_at, password_recommendation_base_at)
SELECT 90000000 + n, CONCAT('bulk-', 90000000 + n, '@bulk.test'), 'bulk-fixture-hash', '대량 실험 회원', 'USER',
       @base - INTERVAL 1 DAY, @base - INTERVAL 1 DAY, @base - INTERVAL 1 DAY
FROM bulk_seq WHERE n <= 100000;
INSERT INTO wallets (member_id, balance, updated_at)
SELECT 90000000 + n, 1000000, @base - INTERVAL 1 DAY FROM bulk_seq WHERE n <= 100000;

-- 충전 1,000,000건을 10만 건씩 나눠 넣는다.
DROP PROCEDURE IF EXISTS bulk_seed_topups;
DELIMITER //
CREATE PROCEDURE bulk_seed_topups()
BEGIN
  DECLARE chunk INT DEFAULT 0;
  WHILE chunk < 10 DO
    INSERT INTO wallet_topups (
      id, member_id, toss_order_id, amount, currency, is_test, payment_key, status,
      approval_request_key, last_error_code, created_at, updated_at, processing_started_at,
      approved_at, completed_at, recovery_attempt_count, next_recovery_at)
    SELECT @topup_offset + n,
           CASE WHEN n % 20 = 0 THEN 90000001 ELSE 90000002 + (n * 7919) % 99999 END,
           CONCAT('bulk_', LPAD(n, 7, '0')),
           ELT(1 + n % 4, 10000, 30000, 50000, 100000),
           'KRW', 1,
           CASE WHEN n % 1000 BETWEEN 995 AND 998 THEN NULL ELSE CONCAT('bulk_pk_', n) END,
           CASE WHEN n % 1000 < 970 THEN 'COMPLETED'
                WHEN n % 1000 < 995 THEN 'FAILED'
                WHEN n % 1000 < 999 THEN 'READY'
                ELSE 'UNKNOWN' END,
           LOWER(UUID()),
           CASE WHEN n % 1000 BETWEEN 970 AND 994 THEN 'PAYMENT_REJECTED'
                WHEN n % 1000 = 999 THEN 'PROVIDER_UNAVAILABLE' END,
           @base + INTERVAL (n * 31536000) MICROSECOND,
           @base + INTERVAL (n * 31536000 + IF(n % 1000 = 999, 3600, 7) * 1000000) MICROSECOND,
           CASE WHEN n % 1000 BETWEEN 995 AND 998 THEN NULL ELSE @base + INTERVAL (n * 31536000 + 5000000) MICROSECOND END,
           CASE WHEN n % 1000 < 970 THEN @base + INTERVAL (n * 31536000 + 6000000) MICROSECOND END,
           CASE WHEN n % 1000 < 970 THEN @base + INTERVAL (n * 31536000 + 7000000) MICROSECOND END,
           IF(n % 1000 = 999, 8, 0),
           CASE WHEN n % 1000 = 999 THEN @base + INTERVAL (n * 31536000 + 3600000000) MICROSECOND END
    FROM bulk_seq WHERE n > chunk * 100000 AND n <= (chunk + 1) * 100000;
    SET chunk = chunk + 1;
  END WHILE;
END //
DELIMITER ;
CALL bulk_seed_topups();
DROP PROCEDURE bulk_seed_topups;

-- 원장: 회원별 초기 지급 1건
INSERT INTO wallet_entries (member_id, payment_id, topup_id, type, amount_delta, balance_after, event_key, created_at)
SELECT 90000000 + n, NULL, NULL, 'INITIAL_GRANT', 1000000, 1000000, CONCAT('INITIAL_GRANT:', 90000000 + n), @base - INTERVAL 1 DAY
FROM bulk_seq WHERE n <= 100000;

-- 원장: COMPLETED 충전마다 TOPUP 1건, 잔액은 회원별 누적
DROP PROCEDURE IF EXISTS bulk_seed_entries;
DELIMITER //
CREATE PROCEDURE bulk_seed_entries()
BEGIN
  DECLARE chunk INT DEFAULT 0;
  DROP TABLE IF EXISTS bulk_running;
  CREATE TABLE bulk_running (
    topup_id BIGINT PRIMARY KEY, member_id BIGINT NOT NULL, amount BIGINT NOT NULL,
    balance_after BIGINT NOT NULL, completed_at DATETIME(6) NOT NULL) ENGINE=InnoDB;
  INSERT INTO bulk_running
  SELECT id, member_id, amount,
         1000000 + SUM(amount) OVER (PARTITION BY member_id ORDER BY completed_at, id),
         completed_at
  FROM wallet_topups
  WHERE member_id BETWEEN 90000001 AND 90100000 AND status = 'COMPLETED';
  WHILE chunk < 10 DO
    INSERT INTO wallet_entries (member_id, payment_id, topup_id, type, amount_delta, balance_after, event_key, created_at)
    SELECT member_id, NULL, topup_id, 'TOPUP', amount, balance_after, CONCAT('TOPUP:', topup_id), completed_at
    FROM bulk_running
    WHERE topup_id > @topup_offset + chunk * 100000 AND topup_id <= @topup_offset + (chunk + 1) * 100000;
    SET chunk = chunk + 1;
  END WHILE;
  UPDATE wallets w
  JOIN (SELECT member_id, MAX(balance_after) AS balance, MAX(completed_at) AS at
        FROM bulk_running GROUP BY member_id) r ON r.member_id = w.member_id
  SET w.balance = r.balance, w.updated_at = r.at;
  DROP TABLE bulk_running;
END //
DELIMITER ;
CALL bulk_seed_entries();
DROP PROCEDURE bulk_seed_entries;

DROP TABLE bulk_seq;
DROP TABLE bulk_digits;
ANALYZE TABLE members, wallets, wallet_topups, wallet_entries;

SELECT status, COUNT(*) AS topups FROM wallet_topups WHERE member_id BETWEEN 90000001 AND 90100000 GROUP BY status ORDER BY status;
SELECT type, COUNT(*) AS entries FROM wallet_entries WHERE member_id BETWEEN 90000001 AND 90100000 GROUP BY type ORDER BY type;
