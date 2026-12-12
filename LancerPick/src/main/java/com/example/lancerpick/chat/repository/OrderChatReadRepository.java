package com.example.lancerpick.chat.repository;

import com.example.lancerpick.chat.entity.OrderChatRead;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 주문 대화 읽음 위치. 메시지 큐가 없으므로 동시성은 DB 한 문장의 원자성에 맡긴다.
 *
 * <ul>
 *   <li>행은 메시지 전송 트랜잭션(주문 배타 잠금 아래)에서만 만든다. 같은 주문의 전송은 잠금으로 직렬화되므로 행 생성이
 *       서로 겹치지 않는다. 읽음 처리 API는 행을 만들지 않고 아래 조건부 UPDATE만 한다.
 *   <li>{@link #advance}는 "기존 값보다 클 때만" 바꾸는 한 문장이다. 여러 탭·기기의 동시 요청이나 늦게 도착한 요청이
 *       읽음 위치를 되돌리지 않고, 값이 같거나 작으면 쓰지 않는다.
 * </ul>
 */
public interface OrderChatReadRepository extends JpaRepository<OrderChatRead, OrderChatRead.Key> {
    /** 영속성 컨텍스트를 비우지 않는다. 전송 트랜잭션의 주문 엔티티를 분리하지 않기 위해서다. */
    @Modifying(flushAutomatically = true)
    @Query("update OrderChatRead r set r.lastReadSequence = :sequence, r.updatedAt = :at"
            + " where r.memberId = :memberId and r.orderId = :orderId and r.lastReadSequence < :sequence")
    int advance(
            @Param("memberId") long memberId,
            @Param("orderId") long orderId,
            @Param("sequence") long sequence,
            @Param("at") LocalDateTime at);

    @Query("select r.lastReadSequence from OrderChatRead r where r.memberId = :memberId and r.orderId = :orderId")
    Optional<Long> findPosition(@Param("memberId") long memberId, @Param("orderId") long orderId);
}
