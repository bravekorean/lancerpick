package com.example.lancerpick.common.realtime;

/**
 * 커밋 뒤 전달하는 조회 갱신 신호. 거래·알림·대화 목록 본문은 REST에서 조회한다.
 *
 * @param chats 안 읽은 대화방 수·대화 목록이 바뀌었을 수 있음(새 메시지, 다른 기기의 읽음 처리)
 */
public record LiveChange(long memberId, String orderId, boolean notifications, boolean chats) {
    public record OrderChanged(long orderId, long buyerId, long sellerId) {}

    public static LiveChange notifications(long memberId) {
        return new LiveChange(memberId, null, true, false);
    }

    public static LiveChange chats(long memberId) {
        return new LiveChange(memberId, null, false, true);
    }
}
