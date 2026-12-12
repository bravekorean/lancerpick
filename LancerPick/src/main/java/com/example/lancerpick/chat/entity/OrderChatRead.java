package com.example.lancerpick.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDateTime;
import lombok.Getter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 회원이 주문 대화에서 확인한 마지막 메시지 순번. 대화 목록 조회의 조인용으로만 매핑하고,
 * 쓰기는 {@link com.example.lancerpick.chat.repository.OrderChatReads}의 단일 upsert 문으로만 한다.
 */
@Getter
@Entity
@Table(name = "order_chat_reads")
@IdClass(OrderChatRead.Key.class)
public class OrderChatRead {
    @Id
    @Column(name = "member_id", nullable = false, updatable = false)
    private long memberId;

    @Id
    @Column(name = "order_id", nullable = false, updatable = false)
    private long orderId;

    @Column(name = "last_read_sequence", nullable = false, insertable = false, updatable = false)
    private long lastReadSequence;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime updatedAt;

    protected OrderChatRead() {}

    public record Key(long memberId, long orderId) implements Serializable {}
}
