package com.example.lancerpick.chat.controller;

import com.example.lancerpick.chat.dto.ChatUnreadCountResponse;
import com.example.lancerpick.chat.dto.MarkChatReadRequest;
import com.example.lancerpick.chat.service.OrderChatReadService;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.security.CurrentMemberId;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class OrderChatReadController {
    private final OrderChatReadService reads;
    private final CurrentMemberId members;

    /** 읽음 위치는 앞으로만 움직이므로 같은 요청을 다시 보내도 결과가 같다. */
    @PutMapping("/api/orders/{orderId}/chat/read")
    public ResponseEntity<Void> markRead(
            Authentication authentication,
            @PathVariable @Min(1) long orderId,
            @RequestBody(required = false) MarkChatReadRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "읽음 처리할 메시지 순번을 확인해 주세요.");
        }
        reads.markRead(members.require(authentication), orderId, request.sequence());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/me/order-chats/unread-count")
    public ResponseEntity<ChatUnreadCountResponse> unreadCount(Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(reads.unreadCount(members.require(authentication)));
    }
}
