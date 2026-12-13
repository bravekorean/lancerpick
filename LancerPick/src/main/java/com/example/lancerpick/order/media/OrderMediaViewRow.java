package com.example.lancerpick.order.media;

/** 조회 권한 판단에 필요한 값. productHidden·productSaleStatus는 주문 상품이 없으면 null. */
public record OrderMediaViewRow(
        String publicId,
        Long orderId,
        long uploaderMemberId,
        OrderMediaPurpose purpose,
        OrderMediaStatus status,
        Long buyerId,
        Long sellerId,
        Boolean productHidden,
        String productSaleStatus,
        String contentType,
        long fileSize) {
    /** 후기 사진만, 후기 목록 공개 조건(상품 숨김 아님·판매 중)과 같을 때 공개. 납품 사진은 항상 비공개. */
    public boolean publiclyVisible() {
        return purpose == OrderMediaPurpose.REVIEW
                && status == OrderMediaStatus.ATTACHED
                && Boolean.FALSE.equals(productHidden)
                && "ON_SALE".equals(productSaleStatus);
    }

    public boolean isParticipant(long memberId) {
        return Long.valueOf(memberId).equals(buyerId) || Long.valueOf(memberId).equals(sellerId);
    }

    public String storageKey() {
        return OrderMedia.storageKey(publicId);
    }
}
