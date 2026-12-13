-- 후기 복합 FK 대상. 납품은 V5의 uk_deliveries_id_order(id, order_id)를 쓴다.
ALTER TABLE reviews ADD UNIQUE KEY uk_reviews_id_order (id, order_id);

-- 구매 요청·납품·후기 사진. 파일 내용은 저장소(로컬 폴더 또는 S3)의 order-media/{public_id}에 두고 이 표는 메타데이터와 상태만 가진다.
-- REQUEST는 업로드 때 고른 상품(product_id)을 기록하고, 그 상품의 주문을 만들 때 order_id를 채운다. 납품과 후기는 업로드 때 주문이 정해진다.
-- 납품 회차와 후기는 제출 뒤 바꿀 수 없으므로 연결된 사진도 떼거나 바꾸지 않는다(DETACHED 상태 없음).
--
-- 상태 흐름
--   UPLOADING: 행을 먼저 만들고 저장소에 올리는 중. 결과가 불명확하면 이 상태로 남고 청소 작업이 지운다.
--   TEMP: 저장소에 올라갔고 아직 납품·후기에 연결되지 않음. 올린 회원과 관리자만 볼 수 있다. 올린 회원이 지울 수 있다.
--   ATTACHED: 납품(delivery_id) 또는 후기(review_id)에 연결됨. 연결 뒤에는 바뀌지 않는다.
--   DELETING: 삭제 대상으로 확정됨(본인 삭제 또는 청소 작업). 어떤 납품·후기에도 연결할 수 없다. 저장소 삭제 후 행을 지운다.
CREATE TABLE order_media (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id BIGINT NULL,
    product_id BIGINT NULL,
    uploader_member_id BIGINT NOT NULL,
    purpose VARCHAR(10) COLLATE utf8mb4_0900_as_cs NOT NULL,
    status VARCHAR(10) COLLATE utf8mb4_0900_as_cs NOT NULL,
    delivery_id BIGINT NULL,
    review_id BIGINT NULL,
    content_type VARCHAR(100) NOT NULL,
    file_size BIGINT NOT NULL,
    sha256 BINARY(32) NOT NULL,
    display_order INT NULL,
    delete_attempts INT NOT NULL DEFAULT 0,
    last_delete_error_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_media_public_id (public_id),
    KEY ix_order_media_delivery (delivery_id, order_id, display_order),
    KEY ix_order_media_review (review_id, order_id, display_order),
    -- 상태만 바꾸는 삭제 확정 시 부모 주문·회원 FK를 다시 잠그지 않도록 FK 인덱스에서 status를 분리한다.
    KEY ix_order_media_order (order_id, purpose),
    KEY ix_order_media_uploader (uploader_member_id),
    KEY ix_order_media_product (product_id),
    KEY ix_order_media_uploader_pending (purpose, uploader_member_id, status),
    KEY ix_order_media_cleanup (status, updated_at),
    CONSTRAINT fk_order_media_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT fk_order_media_uploader FOREIGN KEY (uploader_member_id) REFERENCES members (id),
    CONSTRAINT fk_order_media_product FOREIGN KEY (product_id) REFERENCES products (id),
    -- 복합 FK: 사진의 주문과 납품·후기의 주문이 같아야 한다(다른 주문의 기록에 붙을 수 없다).
    CONSTRAINT fk_order_media_delivery FOREIGN KEY (delivery_id, order_id) REFERENCES deliveries (id, order_id),
    CONSTRAINT fk_order_media_review FOREIGN KEY (review_id, order_id) REFERENCES reviews (id, order_id),
    CONSTRAINT ck_order_media_purpose CHECK (purpose IN ('DELIVERY', 'REVIEW', 'REQUEST')),
    CONSTRAINT ck_order_media_status CHECK (status IN ('UPLOADING', 'TEMP', 'ATTACHED', 'DELETING')),
    CONSTRAINT ck_order_media_target CHECK (
        (purpose = 'REQUEST' AND product_id IS NOT NULL AND delivery_id IS NULL AND review_id IS NULL AND ((status = 'ATTACHED') = (order_id IS NOT NULL)))
        OR (purpose = 'DELIVERY' AND product_id IS NULL AND order_id IS NOT NULL AND review_id IS NULL AND ((status = 'ATTACHED') = (delivery_id IS NOT NULL)))
        OR (purpose = 'REVIEW' AND product_id IS NULL AND order_id IS NOT NULL AND delivery_id IS NULL AND ((status = 'ATTACHED') = (review_id IS NOT NULL)))),
    CONSTRAINT ck_order_media_order CHECK ((status = 'ATTACHED') = (display_order IS NOT NULL)
        AND (display_order IS NULL OR display_order BETWEEN 0 AND 9)),
    CONSTRAINT ck_order_media_size CHECK (file_size BETWEEN 1 AND 5242880),
    CONSTRAINT ck_order_media_attempts CHECK (delete_attempts >= 0),
    CONSTRAINT ck_order_media_time CHECK (updated_at >= created_at)
) ENGINE=InnoDB;
