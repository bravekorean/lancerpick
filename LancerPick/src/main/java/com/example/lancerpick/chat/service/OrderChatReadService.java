package com.example.lancerpick.chat.service;

import com.example.lancerpick.chat.dto.ChatUnreadCountResponse;
import com.example.lancerpick.chat.repository.OrderChatReadRepository;
import com.example.lancerpick.chat.repository.OrderChatThreadQueries;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.order.repository.OrderRepository;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 대화 읽음 처리와 안 읽은 대화방 수. 주문·회원 잠금을 잡지 않아 메시지 전송·주문 상태 변경과 대기하지 않는다.
 * 나중에 실시간 푸시를 붙이면 개수가 바뀌는 지점은 메시지 저장({@code ChatMessageStored})과 {@link #markRead}이다.
 */
@Service
@RequiredArgsConstructor
public class OrderChatReadService {
    private final OrderRepository orders;
    private final OrderChatReadRepository reads;
    private final OrderChatThreadQueries threads;
    private final Clock clock;

    /**
     * 화면에 표시한 순번까지 읽음 처리한다. 주문의 마지막 순번은 잠금 없이 확인한다. 순번은 줄지 않으므로 그보다 큰 값은
     * 마지막 순번까지만 반영하고, 0(메시지 없음)은 저장하지 않는다. 행을 만들지 않고 조건부 UPDATE 한 문장만 실행한다.
     * 메시지가 있는 주문의 읽음 행은 전송 트랜잭션(또는 V16 이관)이 이미 만들었다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markRead(long memberId, long orderId, String sequenceText) {
        long sequence = parseSequence(sequenceText);
        if (orderId < 1) throw invalid();
        var order = orders.findById(orderId)
                .filter(value -> value.getBuyerId() == memberId || value.getSellerId() == memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "주문 대화를 찾을 수 없습니다."));
        long effective = Math.min(sequence, order.getChatSequence());
        if (effective < 1) return;
        reads.advance(memberId, orderId, effective, UtcTimes.nowMicros(clock));
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public ChatUnreadCountResponse unreadCount(long memberId) {
        return new ChatUnreadCountResponse(threads.unreadRooms(memberId));
    }

    private static long parseSequence(String text) {
        if (text == null || !text.matches("[0-9]{1,19}")) throw invalid();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException overflow) {
            throw invalid();
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "읽음 처리할 메시지 순번을 확인해 주세요.");
    }
}
