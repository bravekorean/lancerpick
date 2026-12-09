/**
 * 실시간 전송이 없는 화면의 다시 조회 주기(ms). 상대방의 주문·알림 변경을 몇 초 안에 보이게 한다.
 * 백그라운드 탭은 조회하지 않도록 사용처에서 refetchIntervalInBackground: false를 함께 둔다.
 */
export const LIVE_REFRESH_MS = 3_000
/** 목록처럼 덜 급한 화면의 다시 조회 주기(ms). */
export const LIST_REFRESH_MS = 5_000
