package com.example.lancerpick.chat.repository;

import com.example.lancerpick.chat.entity.OrderChatMessage;
import com.example.lancerpick.chat.entity.QOrderChatMessage;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.springframework.stereotype.Repository;

@Repository
public class OrderChatMessageQueries {
    private final JPAQueryFactory queryFactory;

    public OrderChatMessageQueries(EntityManager entityManager) {
        this.queryFactory = new JPAQueryFactory(entityManager);
    }

    public List<OrderChatMessage> find(long orderId, Long beforeSequence, Long afterSequence, int limit) {
        var message = QOrderChatMessage.orderChatMessage;
        var query = queryFactory.selectFrom(message).where(message.orderId.eq(orderId));
        if (afterSequence != null) {
            return query.where(message.sequence.gt(afterSequence))
                    .orderBy(message.sequence.asc())
                    .limit(limit)
                    .fetch();
        }
        if (beforeSequence != null) {
            query.where(message.sequence.lt(beforeSequence));
        }
        return query.orderBy(message.sequence.desc()).limit(limit).fetch();
    }

    /** 회원이 이 주문에서 마지막으로 보낸 메시지 순번. 보낸 적이 없으면 0. */
    public long lastSentSequence(long orderId, long senderId) {
        var message = QOrderChatMessage.orderChatMessage;
        Long sequence = queryFactory
                .select(message.sequence.max())
                .from(message)
                .where(message.orderId.eq(orderId), message.senderId.eq(senderId))
                .fetchOne();
        return sequence == null ? 0L : sequence;
    }
}
