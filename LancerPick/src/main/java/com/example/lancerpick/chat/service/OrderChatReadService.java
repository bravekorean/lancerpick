package com.example.lancerpick.chat.service;

import com.example.lancerpick.chat.dto.ChatUnreadCountResponse;
import com.example.lancerpick.chat.repository.OrderChatReadRepository;
import com.example.lancerpick.chat.repository.OrderChatThreadQueries;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.realtime.LiveChange;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.order.service.OrderCommandLocks;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 대화 읽음 처리와 안 읽은 대화방 수. 주문·회원 잠금을 잡지 않아 메시지 전송·주문 상태 변경과 대기하지 않는다.
 * 개수가 바뀌는 지점은 메시지 저장({@code ChatMessageStored})과 {@link #markRead}이며, 둘 다 커밋 뒤 실시간 갱신 신호를 남긴다.
 */
@Service
@RequiredArgsConstructor
public class OrderChatReadService {
    private final OrderRepository orders;
    private final OrderChatReadRepository reads;
    private final OrderChatThreadQueries threads;
    private final OrderCommandLocks locks;
    private final OrderChatReadRows readRows;
    private final ApplicationEventPublisher publisher;
    private final Clock clock;

    /**
     * 화면에 표시한 순번까지 읽음 처리한다. 주문의 마지막 순번은 잠금 없이 확인한다. 순번은 줄지 않으므로 그보다 큰 값은
     * 마지막 순번까지만 반영하고, 0(메시지 없음)은 저장하지 않는다.
     *
     * <p>평소에는 잠금 없는 조건부 UPDATE 한 문장으로 끝난다. 바뀐 행이 없고 읽음 행 자체가 없을 때만(구버전 서버가 V16 이후
     * 행 없이 메시지를 저장한 경우) 전송과 같은 잠금 순서로 행을 만든 뒤 다시 반영한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markRead(long memberId, long orderId, String sequenceText) {
        long sequence = parseSequence(sequenceText);
        if (orderId < 1) throw invalid();
        var order = orders.findById(orderId)
                .filter(value -> value.getBuyerId() == memberId || value.getSellerId() == memberId)
                .orElseThrow(OrderChatReadService::notFound);
        long effective = Math.min(sequence, order.getChatSequence());
        if (effective < 1) return;
        var at = UtcTimes.nowMicros(clock);
        if (advance(memberId, orderId, effective, at)) {
            publishChats(memberId);
            return;
        }
        var position = reads.findPosition(memberId, orderId);
        if (position.isPresent()) {
            // 이미 같거나 앞에 있으면 끝. 첫 UPDATE와 이 조회 사이에 전송이 행을 만들었다면 한 번 더 올린다.
            if (position.get() < effective && advance(memberId, orderId, effective, at)) publishChats(memberId);
            return;
        }
        var locked = locks.lockParticipantOrder(memberId, orderId, OrderChatReadService::notFound);
        // 복구로 상태가 바뀐 회원(행 생성으로 읽음이 된 양측 + 이어서 위치가 오른 본인)에게 한 번씩만 알린다.
        var changed = new HashSet<>(readRows.ensure(locked, at));
        if (advance(memberId, orderId, effective, at)) changed.add(memberId);
        changed.forEach(this::publishChats);
    }

    private boolean advance(long memberId, long orderId, long sequence, LocalDateTime at) {
        return reads.advance(memberId, orderId, sequence, at) > 0;
    }

    /** 커밋 뒤 그 회원의 모든 탭·기기에 배지 갱신 신호를 보낸다. 롤백되면 보내지 않는다(TransactionalEventListener). */
    private void publishChats(long memberId) {
        publisher.publishEvent(LiveChange.chats(memberId));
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

    private static BusinessException notFound() {
        return new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "주문 대화를 찾을 수 없습니다.");
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, "읽음 처리할 메시지 순번을 확인해 주세요.");
    }
}
