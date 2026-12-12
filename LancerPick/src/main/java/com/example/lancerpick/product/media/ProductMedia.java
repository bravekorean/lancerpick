package com.example.lancerpick.product.media;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 판매글 사진·첨부 파일 메타데이터. 상태 변경은 {@link ProductMediaTransactions}·{@link ProductMediaLinker}의 조건부 UPDATE로만
 * 한다(엔티티 필드를 바꿔 저장하지 않는다). 그래야 "현재 상태가 맞을 때만 바꾼다"는 조건이 한 문장 안에서 원자적으로 지켜진다.
 */
@lombok.Getter
@Entity
@Table(name = "product_media")
public class ProductMedia {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "public_id")
    private String publicId;

    @Column(name = "owner_member_id")
    private Long ownerMemberId;

    @Column(name = "product_id")
    private Long productId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind")
    private ProductMediaKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "status")
    private ProductMediaStatus status;

    @Column(name = "original_name")
    private String originalName;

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

    protected ProductMedia() {}

    static ProductMedia uploading(
            String publicId,
            long ownerMemberId,
            ProductMediaKind kind,
            String originalName,
            String contentType,
            long fileSize,
            byte[] sha256,
            LocalDateTime now) {
        var media = new ProductMedia();
        media.publicId = publicId;
        media.ownerMemberId = ownerMemberId;
        media.kind = kind;
        media.status = ProductMediaStatus.UPLOADING;
        media.originalName = originalName;
        media.contentType = contentType;
        media.fileSize = fileSize;
        media.sha256 = sha256.clone();
        media.deleteAttempts = 0;
        media.createdAt = now;
        media.updatedAt = now;
        return media;
    }

    public String storageKey() {
        return storageKey(publicId);
    }

    public static String storageKey(String publicId) {
        return "product-media/" + publicId;
    }
}
