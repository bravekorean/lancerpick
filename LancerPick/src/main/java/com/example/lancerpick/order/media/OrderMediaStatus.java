package com.example.lancerpick.order.media;

/** V18 order_media 상태. 납품·후기는 제출 뒤 바뀌지 않으므로 판매글과 달리 DETACHED가 없다. */
public enum OrderMediaStatus {
    UPLOADING,
    TEMP,
    ATTACHED,
    DELETING
}
