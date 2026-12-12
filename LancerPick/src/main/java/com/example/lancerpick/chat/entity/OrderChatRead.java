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
 * 회원이 주문 대화에서 확인한 마지막 메시지 순번. 행은 메시지 전송 트랜잭션에서 {@link #start}로 만들고,
 * 이후 값 변경은 {@link com.example.lancerpick.chat.repository.OrderChatReadRepository#advance}의 조건부 UPDATE로만 한다.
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

    @Column(name = "last_read_sequence", nullable = false, updatable = false)
    private long lastReadSequence;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "updated_at", nullable = false, updatable = false)
    private LocalDateTime updatedAt;

    protected OrderChatRead() {}

    /** 아직 읽음 행이 없는 당사자의 시작 위치. 0은 아무것도 읽지 않았다는 뜻이다. */
    public static OrderChatRead start(long memberId, long orderId, long sequence, LocalDateTime at) {
        if (memberId < 1 || orderId < 1 || sequence < 0 || at == null) {
            throw new IllegalArgumentException("Invalid chat read position");
        }
        var read = new OrderChatRead();
        read.memberId = memberId;
        read.orderId = orderId;
        read.lastReadSequence = sequence;
        read.updatedAt = at;
        return read;
    }

    public record Key(long memberId, long orderId) implements Serializable {}
}
