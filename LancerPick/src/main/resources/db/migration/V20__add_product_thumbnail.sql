-- 목록 카드 썸네일. 판매자가 본문 사진 중 하나를 고르고, 고르지 않았거나 고른 사진이 본문에서 빠지면 본문 첫 사진을 쓴다.
-- 서버가 등록·수정 때 실제로 보여 줄 값(product_media.public_id)을 계산해 저장하므로 목록 조회는 이 열만 읽는다. 사진이 없으면 NULL.
ALTER TABLE products
    ADD COLUMN thumbnail_media_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER preparation_description;

-- 기존 글은 본문에 연결된 첫 사진(표시 순서 기준)으로 채운다.
UPDATE products p
SET p.thumbnail_media_id = (
    SELECT m.public_id
    FROM product_media m
    WHERE m.product_id = p.id AND m.kind = 'IMAGE' AND m.status = 'ATTACHED'
    ORDER BY m.display_order, m.id
    LIMIT 1);
