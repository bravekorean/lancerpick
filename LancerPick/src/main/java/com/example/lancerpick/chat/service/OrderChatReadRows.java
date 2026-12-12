package com.example.lancerpick.chat.service;

import com.example.lancerpick.chat.entity.OrderChatRead;
import com.example.lancerpick.chat.repository.OrderChatMessageQueries;
import com.example.lancerpick.chat.repository.OrderChatReadRepository;
import com.example.lancerpick.order.entity.Order;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 대화 읽음 행 생성. 메시지 전송과 읽음 복구가 같은 규칙으로 쓴다.
 * 반드시 {@code OrderCommandLocks.lockParticipantOrder}(회원 공유 → 주문 배타) 아래에서 호출한다.
 * 같은 주문의 호출은 그 잠금으로 직렬화되므로 행이 두 번 만들어지지 않는다.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class OrderChatReadRows {
    private final OrderChatReadRepository reads;
    private final OrderChatMessageQueries messages;

    /**
     * 양측 당사자 중 읽음 행이 없는 사람의 행을 만든다. 시작 위치는 그 사람이 마지막으로 보낸 메시지 순번이다.
     * 구버전 서버가 V16 이후 행 없이 메시지를 저장한 경우에도 내 메시지 때문에 내 방이 안 읽음으로 남지 않게 한다.
     */
    public void ensure(Order order, LocalDateTime at) {
        long orderId = order.getId();
        for (long participant : new long[] {order.getBuyerId(), order.getSellerId()}) {
            if (!reads.existsById(new OrderChatRead.Key(participant, orderId))) {
                reads.save(
                        OrderChatRead.start(participant, orderId, messages.lastSentSequence(orderId, participant), at));
            }
        }
    }
}
