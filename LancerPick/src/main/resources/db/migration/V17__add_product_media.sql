-- 판매글 본문 사진과 첨부 파일. 파일 내용은 저장소(로컬 폴더 또는 S3)에 두고 이 표는 메타데이터와 상태만 가진다.
-- 저장소 키는 서버가 만든 public_id로만 정해진다(product-media/{public_id}). 클라이언트 파일 이름은 표시용이다.
--
-- 상태 흐름
--   UPLOADING: 행을 먼저 만들고 저장소에 올리는 중. 결과가 불명확하면 이 상태로 남고 청소 작업이 지운다.
--   TEMP: 저장소에 올라갔고 아직 글에 연결되지 않음. 올린 회원과 관리자만 볼 수 있다.
--   ATTACHED: 글(product_id)에 연결됨. 공개 여부는 글의 공개 조건을 따른다.
--   DETACHED: 글에서 빠짐. 24시간 안에 같은 회원의 글에 다시 연결할 수 있다.
--   DELETING: 청소 작업이 삭제 대상으로 확정함. 어떤 글에도 다시 연결할 수 없다. 저장소 삭제 후 행을 지운다.
-- 연결·확정은 모두 "현재 상태 조건이 맞을 때만" 바꾸는 조건부 UPDATE라서 같은 행을 다루는 요청은 행 잠금으로 직렬화된다.
CREATE TABLE product_media (
    id BIGINT NOT NULL AUTO_INCREMENT,
    public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_member_id BIGINT NOT NULL,
    product_id BIGINT NULL,
    kind VARCHAR(10) COLLATE utf8mb4_0900_as_cs NOT NULL,
    status VARCHAR(10) COLLATE utf8mb4_0900_as_cs NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    file_size BIGINT NOT NULL,
    sha256 BINARY(32) NOT NULL,
    display_order INT NULL,
    delete_attempts INT NOT NULL DEFAULT 0,
    last_delete_error_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_product_media_public_id (public_id),
    KEY ix_product_media_product (product_id, kind, display_order),
    KEY ix_product_media_owner_status (owner_member_id, status),
    KEY ix_product_media_cleanup (status, updated_at),
    CONSTRAINT fk_product_media_owner FOREIGN KEY (owner_member_id) REFERENCES members (id),
    CONSTRAINT fk_product_media_product FOREIGN KEY (product_id) REFERENCES products (id),
    CONSTRAINT ck_product_media_kind CHECK (kind IN ('IMAGE', 'ATTACHMENT')),
    CONSTRAINT ck_product_media_status CHECK (status IN ('UPLOADING', 'TEMP', 'ATTACHED', 'DETACHED', 'DELETING')),
    CONSTRAINT ck_product_media_attached CHECK ((status = 'ATTACHED') = (product_id IS NOT NULL)),
    CONSTRAINT ck_product_media_size CHECK (file_size BETWEEN 1 AND 20971520),
    CONSTRAINT ck_product_media_name CHECK (CHAR_LENGTH(original_name) BETWEEN 1 AND 255),
    CONSTRAINT ck_product_media_order CHECK (display_order IS NULL OR display_order BETWEEN 0 AND 99),
    CONSTRAINT ck_product_media_attempts CHECK (delete_attempts >= 0),
    CONSTRAINT ck_product_media_time CHECK (updated_at >= created_at)
) ENGINE=InnoDB;
