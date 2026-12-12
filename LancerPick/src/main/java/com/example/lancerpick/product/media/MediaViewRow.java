package com.example.lancerpick.product.media;

/** 조회 권한 판단에 필요한 값. productHidden·productOnSale·productSellerId는 연결된 글이 없으면 null. */
public record MediaViewRow(
        String publicId,
        long ownerMemberId,
        ProductMediaKind kind,
        ProductMediaStatus status,
        Long productId,
        Long productSellerId,
        Boolean productHidden,
        String productSaleStatus,
        String originalName,
        String contentType,
        long fileSize) {
    /** 상품 공개 상세와 같은 조건: 연결됨 + 숨김 아님 + 판매 중. */
    public boolean publiclyVisible() {
        return status == ProductMediaStatus.ATTACHED
                && Boolean.FALSE.equals(productHidden)
                && "ON_SALE".equals(productSaleStatus);
    }

    public String storageKey() {
        return ProductMedia.storageKey(publicId);
    }
}
