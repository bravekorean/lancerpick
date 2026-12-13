package com.example.lancerpick.order.media;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 구매 요청·납품·후기 사진 메타데이터. 상태 변경은 {@link OrderMediaTransactions}·{@link OrderMediaLinker}의 조건부 UPDATE로만 한다(엔티티
 * 필드를 바꿔 저장하지 않는다).
 */
@lombok.Getter
@Entity
@Table(name = "order_media")
public class OrderMedia {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "public_id")
    private String publicId;

    @Column(name = "order_id")
    private Long orderId;

    /** 구매 요청 사진만: 업로드 때 고른 상품. 그 상품의 주문에만 연결된다. */
    @Column(name = "product_id")
    private Long productId;

    @Column(name = "uploader_member_id")
    private Long uploaderMemberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose")
    private OrderMediaPurpose purpose;

    @Enumerated(EnumType.STRING)
    @Column(name = "status")
    private OrderMediaStatus status;

    @Column(name = "delivery_id")
    private Long deliveryId;

    @Column(name = "review_id")
    private Long reviewId;

    @Column(name = "content_type")
    private String contentType;

    @Column(name = "file_size")
    private long fileSize;

    @Column(name = "sha256", columnDefinition = "BINARY(32)")
    private byte[] sha256;

    @Column(name = "display_order")
    private Integer displayOrder;

    @Column(name = "delete_attempts")
    private int deleteAttempts;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "last_delete_error_at")
    private LocalDateTime lastDeleteErrorAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    protected OrderMedia() {}

    static OrderMedia uploading(
            String publicId,
            Long orderId,
            Long productId,
            long uploaderMemberId,
            OrderMediaPurpose purpose,
            String contentType,
            long fileSize,
            byte[] sha256,
            LocalDateTime now) {
        var media = new OrderMedia();
        media.publicId = publicId;
        media.orderId = orderId;
        media.productId = productId;
        media.uploaderMemberId = uploaderMemberId;
        media.purpose = purpose;
        media.status = OrderMediaStatus.UPLOADING;
        media.contentType = contentType;
        media.fileSize = fileSize;
        media.sha256 = sha256.clone();
        media.deleteAttempts = 0;
        media.createdAt = now;
        media.updatedAt = now;
        return media;
    }

    public static String storageKey(String publicId) {
        return "order-media/" + publicId;
    }
}
