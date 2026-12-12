package com.example.lancerpick.chat.service;

import com.example.lancerpick.chat.entity.OrderChatRead;
import com.example.lancerpick.chat.repository.OrderChatMessageQueries;
import com.example.lancerpick.chat.repository.OrderChatReadRepository;
import com.example.lancerpick.order.entity.Order;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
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
     *
     * @return 행 생성으로 안 읽음이 읽음으로 바뀐 회원. 행이 없으면 위치 0으로 세므로, 시작 위치가 주문의 마지막 순번에
     *     닿은 경우만 해당한다.
     */
    public Set<Long> ensure(Order order, LocalDateTime at) {
        long orderId = order.getId();
        Set<Long> nowRead = new HashSet<>();
        for (long participant : new long[] {order.getBuyerId(), order.getSellerId()}) {
            if (!reads.existsById(new OrderChatRead.Key(participant, orderId))) {
                long start = messages.lastSentSequence(orderId, participant);
                reads.save(OrderChatRead.start(participant, orderId, start, at));
                if (start > 0 && start >= order.getChatSequence()) nowRead.add(participant);
            }
        }
        return nowRead;
    }
}
