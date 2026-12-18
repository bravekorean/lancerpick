package com.example.lancerpick.product.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@lombok.Getter
@Entity
@Table(name = "products")
public class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "seller_id")
    private Long sellerId;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(name = "title")
    private String title;

    @Column(name = "description")
    private String description;

    @Column(name = "scope_description")
    private String scopeDescription;

    @Column(name = "preparation_description")
    private String preparationDescription;

    /** 목록 카드 썸네일(product_media.public_id). 서버가 본문 사진 중에서 계산해 저장한다. 사진이 없으면 null. */
    @Column(name = "thumbnail_media_id")
    private String thumbnailMediaId;

    @Column(name = "price")
    private long price;

    @Column(name = "duration_days")
    private int durationDays;

    @Column(name = "sale_status")
    private String saleStatus;

    @Column(name = "is_hidden")
    private boolean hidden;

    @Column(name = "version")
    private long version;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    protected Product() {}

    public static Product create(
            long sellerId, com.example.lancerpick.product.dto.ProductWriteInput input, LocalDateTime now) {
        Product product = new Product();
        product.sellerId = sellerId;
        product.assign(input);
        product.saleStatus = "ON_SALE";
        product.hidden = false;
        product.version = 0;
        product.createdAt = now;
        product.updatedAt = now;
        return product;
    }

    public boolean revise(com.example.lancerpick.product.dto.ProductWriteInput input, LocalDateTime now) {
        boolean same = categoryId == input.categoryId()
                && title.equals(input.title())
                && description.equals(input.description())
                && scopeDescription.equals(input.scopeDescription())
                && preparationDescription.equals(input.preparationDescription())
                && price == input.priceAmount()
                && durationDays == input.durationDays();
        if (same) return false;
        if (now.isBefore(updatedAt)) throw new IllegalStateException("Invalid product clock");
        assign(input);
        version = Math.incrementExact(version);
        updatedAt = now;
        return true;
    }

    /** 본문 외 연결(첨부 파일)만 바뀐 수정. 내용 필드는 그대로 두고 버전과 수정 시각만 올린다. */
    public void touch(LocalDateTime now) {
        if (now == null || now.isBefore(updatedAt)) throw new IllegalStateException("Invalid product clock");
        version = Math.incrementExact(version);
        updatedAt = now;
    }

    /**
     * 썸네일을 정한다. 요청한 사진이 본문 사진 목록에 있으면 그 사진, 아니면 본문 첫 사진, 사진이 없으면 null.
     * 값이 바뀌었는지 돌려준다(버전·수정 시각은 호출한 쪽이 revise/touch로 올린다).
     */
    public boolean chooseThumbnail(String requested, java.util.List<String> imageIds) {
        String next = requested != null && imageIds.contains(requested)
                ? requested
                : imageIds.isEmpty() ? null : imageIds.getFirst();
        if (java.util.Objects.equals(thumbnailMediaId, next)) return false;
        thumbnailMediaId = next;
        return true;
    }

    public boolean changeSaleStatus(String status, LocalDateTime now) {
        if (!"ON_SALE".equals(status) && !"STOPPED".equals(status)) {
            throw new IllegalArgumentException("Invalid product sale status");
        }
        if (saleStatus.equals(status)) return false;
        if (now == null || now.isBefore(updatedAt)) throw new IllegalStateException("Invalid product clock");
        saleStatus = status;
        version = Math.incrementExact(version);
        updatedAt = now;
        return true;
    }

    private void assign(com.example.lancerpick.product.dto.ProductWriteInput input) {
        categoryId = input.categoryId();
        title = input.title();
        description = input.description();
        scopeDescription = input.scopeDescription();
        preparationDescription = input.preparationDescription();
        price = input.priceAmount();
        durationDays = input.durationDays();
    }

    public boolean moderate(boolean hidden, long expected, LocalDateTime at) {
        if (version != expected) return false;
        if (at == null || at.isBefore(updatedAt)) throw new IllegalStateException("Invalid product clock");
        this.hidden = hidden;
        version = Math.incrementExact(version);
        updatedAt = at;
        return true;
    }
}
