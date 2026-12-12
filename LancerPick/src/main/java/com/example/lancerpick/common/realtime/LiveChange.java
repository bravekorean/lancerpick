package com.example.lancerpick.common.realtime;

/** 커밋 뒤 전달하는 조회 갱신 신호. 거래·알림 본문은 REST에서 조회한다. */
public record LiveChange(long memberId, String orderId, boolean notifications) {
    public record OrderChanged(long orderId, long buyerId, long sellerId) {}

    public static LiveChange notifications(long memberId) {
        return new LiveChange(memberId, null, true);
    }
}
