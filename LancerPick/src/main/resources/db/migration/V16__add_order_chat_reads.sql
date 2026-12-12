-- 주문 대화의 회원별 읽음 위치를 저장한다. 헤더의 "안 읽은 대화방 수"와 대화 목록의 안 읽음 표시에 쓴다.
-- 읽음 위치는 해당 회원이 확인한 마지막 메시지 순번(order_chat_messages.sequence)이다. 주문의 chat_sequence보다
-- 작으면 그 대화방은 안 읽음이다. 메시지 테이블은 세지 않으므로 메시지 수와 관계없이 주문 수만큼만 읽는다.
--
-- 값은 앞으로만 움직인다. 갱신은 INSERT ... ON DUPLICATE KEY UPDATE GREATEST(...) 한 문장으로 하므로
-- 여러 탭·기기의 동시 요청이나 늦게 도착한 요청이 값을 되돌리지 않는다. 주문·회원 행은 잠그지 않는다.
CREATE TABLE order_chat_reads (
    member_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    last_read_sequence BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (member_id, order_id),
    KEY ix_order_chat_reads_order (order_id),
    CONSTRAINT fk_order_chat_reads_member FOREIGN KEY (member_id) REFERENCES members (id),
    CONSTRAINT fk_order_chat_reads_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT ck_order_chat_reads_sequence CHECK (last_read_sequence >= 0)
) ENGINE=InnoDB;

-- 배포 전까지 쌓인 대화는 양측 모두 읽은 것으로 시작한다(2026-12-12 사용자 결정).
-- 배포 직후 오래된 거래 대화가 한꺼번에 안 읽음으로 표시되지 않게 한다. 메시지가 없는 주문은 행을 만들지 않는다.
INSERT INTO order_chat_reads (member_id, order_id, last_read_sequence, updated_at)
SELECT o.buyer_id, o.id, o.chat_sequence, UTC_TIMESTAMP(6) FROM orders o WHERE o.chat_sequence > 0
UNION ALL
SELECT o.seller_id, o.id, o.chat_sequence, UTC_TIMESTAMP(6) FROM orders o WHERE o.chat_sequence > 0;
