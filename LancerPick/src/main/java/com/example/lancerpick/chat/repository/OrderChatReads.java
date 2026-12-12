package com.example.lancerpick.chat.repository;

import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import org.springframework.stereotype.Repository;

/**
 * 주문 대화 읽음 위치 저장소. 메시지 큐가 없으므로 동시성은 DB 한 문장의 원자성에 맡긴다.
 *
 * <ul>
 *   <li>갱신은 INSERT ... ON DUPLICATE KEY UPDATE 한 문장이다. 값은 GREATEST로 앞으로만 움직여 여러 탭·기기의 동시
 *       요청이나 늦게 도착한 요청이 읽음 위치를 되돌리지 않는다. 첫 행 생성 경쟁은 기본키가 막는다.
 *   <li>회원·주문 행을 명시적으로 잠그지 않는다. 메시지 전송은 기존 잠금(회원 공유 → 주문 배타) 뒤에 이 행만 갱신한다.
 *   <li>개수 조회는 잠금 없는 일관된 읽기이며 메시지 테이블을 읽지 않는다.
 * </ul>
 */
@Repository
public class OrderChatReads {
    private static final String ADVANCE = """
            INSERT INTO order_chat_reads (member_id, order_id, last_read_sequence, updated_at)
            VALUES (:memberId, :orderId, :sequence, :at) AS incoming
            ON DUPLICATE KEY UPDATE
                updated_at = IF(incoming.last_read_sequence > order_chat_reads.last_read_sequence,
                        incoming.updated_at, order_chat_reads.updated_at),
                last_read_sequence = GREATEST(order_chat_reads.last_read_sequence, incoming.last_read_sequence)
            """;

    /** 구매자·판매자 인덱스를 각각 타도록 두 번 나눠 센다. 읽음 행이 없으면 0까지 읽은 것으로 본다. */
    private static final String UNREAD_ROOMS = """
            SELECT
                (SELECT COUNT(*) FROM orders o
                    LEFT JOIN order_chat_reads r ON r.member_id = :memberId AND r.order_id = o.id
                    WHERE o.buyer_id = :memberId AND o.chat_sequence > COALESCE(r.last_read_sequence, 0))
              + (SELECT COUNT(*) FROM orders o
                    LEFT JOIN order_chat_reads r ON r.member_id = :memberId AND r.order_id = o.id
                    WHERE o.seller_id = :memberId AND o.chat_sequence > COALESCE(r.last_read_sequence, 0))
            """;

    private final EntityManager em;

    public OrderChatReads(EntityManager em) {
        this.em = em;
    }

    /** 읽음 위치를 sequence까지 올린다. 이미 같거나 더 앞이면 값을 바꾸지 않는다. */
    public void advance(long memberId, long orderId, long sequence, LocalDateTime at) {
        if (memberId < 1 || orderId < 1 || sequence < 1 || at == null) {
            throw new IllegalArgumentException("Invalid chat read position");
        }
        em.createNativeQuery(ADVANCE)
                .setParameter("memberId", memberId)
                .setParameter("orderId", orderId)
                .setParameter("sequence", sequence)
                .setParameter("at", at)
                .executeUpdate();
    }

    /** 상대방 메시지가 읽음 위치보다 뒤에 있는 대화방 수. */
    public long unreadRooms(long memberId) {
        var result = (Number) em.createNativeQuery(UNREAD_ROOMS)
                .setParameter("memberId", memberId)
                .getSingleResult();
        return result.longValue();
    }
}
