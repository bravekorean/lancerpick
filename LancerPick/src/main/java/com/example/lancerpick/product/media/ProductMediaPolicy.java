package com.example.lancerpick.product.media;

import java.time.Duration;

/** 판매글 사진·첨부 제한값. 화면(LancerPickFrontend features/products/media.ts)과 같은 값을 쓴다. */
public final class ProductMediaPolicy {
    public static final long IMAGE_MAX_BYTES = 5L * 1024 * 1024;
    public static final long ATTACHMENT_MAX_BYTES = 20L * 1024 * 1024;
    /** 멀티파트 경계·필드 여유를 더한 요청 전체 한도. nginx client_max_body_size와 맞춘다. */
    public static final long REQUEST_MAX_BYTES = 21L * 1024 * 1024;

    public static final int MAX_IMAGES_PER_PRODUCT = 10;
    public static final int MAX_ATTACHMENTS_PER_PRODUCT = 5;
    /** 회원별로 아직 글에 연결되지 않은 업로드(UPLOADING·TEMP) 한도. */
    public static final int MAX_PENDING_PER_MEMBER = 30;
    /** 사진 헤더의 가로·세로 한도. 브라우저가 긴 변 1600px로 줄여 올리므로 넉넉하다. 전체 디코딩은 하지 않는다. */
    public static final int MAX_IMAGE_DIMENSION = 4000;

    /** 운영 사진 서명 URL 유효 시간. 숨김·제거 뒤 접근 유예의 상한이다. */
    public static final Duration IMAGE_URL_TTL = Duration.ofMinutes(10);
    /**
     * 로컬 사진 응답의 브라우저 캐시 상한. 로컬은 매 요청 서버가 권한을 확인하는 우리 출처 응답이다. 운영 S3 객체와 서명 URL 응답은
     * {@link #STORED_CACHE_CONTROL}(no-store)이라 접근 유예의 총상한이 서명 유효 시간 10분이다.
     */
    public static final String IMAGE_CACHE_CONTROL = "private, max-age=300";
    /** 저장소 객체 메타데이터. 사진·첨부 모두 캐시하지 않는다. */
    public static final String STORED_CACHE_CONTROL = "no-store";

    public static final Duration TEMP_RETENTION = Duration.ofHours(24);
    public static final Duration UPLOADING_RETENTION = Duration.ofHours(1);

    private ProductMediaPolicy() {}

    public static long maxBytes(ProductMediaKind kind) {
        return kind == ProductMediaKind.IMAGE ? IMAGE_MAX_BYTES : ATTACHMENT_MAX_BYTES;
    }
}
