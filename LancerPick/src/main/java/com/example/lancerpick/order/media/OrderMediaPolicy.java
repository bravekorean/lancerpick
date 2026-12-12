package com.example.lancerpick.order.media;

import com.example.lancerpick.product.media.ProductMediaPolicy;
import java.time.Duration;

/** 납품·후기 사진 제한값. 화면(LancerPickFrontend features/orders/orderMedia.ts)과 같은 값을 쓴다. 사진 형식·크기는 판매글 사진과 같다. */
public final class OrderMediaPolicy {
    public static final long IMAGE_MAX_BYTES = ProductMediaPolicy.IMAGE_MAX_BYTES;
    public static final int MAX_DELIVERY_PHOTOS = 10;
    public static final int MAX_REVIEW_PHOTOS = 5;

    public static final Duration TEMP_RETENTION = ProductMediaPolicy.TEMP_RETENTION;
    public static final Duration UPLOADING_RETENTION = ProductMediaPolicy.UPLOADING_RETENTION;

    private OrderMediaPolicy() {}

    public static int maxPhotos(OrderMediaPurpose purpose) {
        return purpose == OrderMediaPurpose.DELIVERY ? MAX_DELIVERY_PHOTOS : MAX_REVIEW_PHOTOS;
    }

    /** 주문·목적별 미제출(UPLOADING·TEMP) 사진 한도. 지우고 다시 올리는 여유로 제출 한도의 2배를 둔다. 지운 사진은 곧바로 빠진다. */
    public static int maxPending(OrderMediaPurpose purpose) {
        return maxPhotos(purpose) * 2;
    }
}
