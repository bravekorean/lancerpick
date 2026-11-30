-- 관리자 충전 목록(AdminFinanceQueries.topups)의 생성 시각 역순 정렬에 맞는 인덱스를 추가한다.
-- 목록은 created_at DESC, id DESC로 정렬하고 상태 필터를 선택적으로 건다. 기존 인덱스에는 이 정렬에 맞는 것이 없어
-- 100만 건 실험에서 필터 없는 목록과 상태 필터 목록이 매 요청 해당 행을 모두 정렬했다
-- (전체 첫 페이지 336ms, COMPLETED 첫 페이지 1,176ms). 같은 정의의 인덱스를 실험 DB에 만들었을 때
-- 첫 페이지가 2ms 안팎으로 줄었다(docs/change-history.md#bulk-topup-1m).
--
-- 컬럼·데이터·기존 인덱스는 바꾸지 않는다. 회원 필터는 기존 ix_wallet_topups_member_created,
-- 충전 복구는 기존 ix_topup_recovery·ix_wallet_topups_status_updated를 그대로 쓴다.
-- 한 ALTER TABLE로 두 인덱스를 함께 만든다. ALGORITHM=INPLACE, LOCK=NONE을 명시해 생성 중 읽기·쓰기를 막지 않고,
-- 그렇게 만들 수 없는 환경이면 쓰기를 막는 방식으로 넘어가지 않고 실패한다.
ALTER TABLE wallet_topups
    ADD INDEX ix_wallet_topups_created (created_at DESC, id DESC),
    ADD INDEX ix_wallet_topups_status_created (status, created_at DESC, id DESC),
    ALGORITHM = INPLACE,
    LOCK = NONE;
