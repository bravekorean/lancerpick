-- 구매 요청 사진을 업로드 때 고른 상품에 묶는다. 그 상품의 주문에만 연결된다(V18의 order_media 보완).
-- V18은 이미 main에 있으므로 수정하지 않고 이 파일에서 열·키·CHECK를 바꾼다.
ALTER TABLE order_media
    ADD COLUMN product_id BIGINT NULL AFTER order_id,
    ADD KEY ix_order_media_product (product_id),
    ADD CONSTRAINT fk_order_media_product FOREIGN KEY (product_id) REFERENCES products (id);

-- 이미 주문에 연결된 구매 요청 사진은 주문의 상품으로 채운다.
UPDATE order_media m JOIN orders o ON o.id = m.order_id
SET m.product_id = o.product_id
WHERE m.purpose = 'REQUEST';

-- 아직 연결되지 않은 구매 요청 사진은 어느 상품용인지 알 수 없어 삭제 대상으로 넘긴다(청소 작업이 저장소 파일과 행을 지운다).
UPDATE order_media
SET status = 'DELETING', updated_at = GREATEST(updated_at, UTC_TIMESTAMP(6))
WHERE purpose = 'REQUEST' AND product_id IS NULL AND status IN ('UPLOADING', 'TEMP');

ALTER TABLE order_media DROP CHECK ck_order_media_target;
ALTER TABLE order_media ADD CONSTRAINT ck_order_media_target CHECK (
    (purpose = 'REQUEST' AND (product_id IS NOT NULL OR status = 'DELETING') AND delivery_id IS NULL AND review_id IS NULL
        AND ((status = 'ATTACHED') = (order_id IS NOT NULL)))
    OR (purpose = 'DELIVERY' AND product_id IS NULL AND order_id IS NOT NULL AND review_id IS NULL
        AND ((status = 'ATTACHED') = (delivery_id IS NOT NULL)))
    OR (purpose = 'REVIEW' AND product_id IS NULL AND order_id IS NOT NULL AND delivery_id IS NULL
        AND ((status = 'ATTACHED') = (review_id IS NOT NULL))));
