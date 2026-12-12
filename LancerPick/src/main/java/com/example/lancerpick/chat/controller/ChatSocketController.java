package com.example.lancerpick.chat.controller;

import com.example.lancerpick.chat.dto.ChatSendError;
import com.example.lancerpick.chat.dto.SendChatMessageRequest;
import com.example.lancerpick.chat.realtime.ChatSocketSessions;
import com.example.lancerpick.chat.service.ChatRealtimeDelivery;
import com.example.lancerpick.chat.service.OrderChatService;
import com.example.lancerpick.common.exception.BusinessException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.handler.annotation.support.MethodArgumentTypeMismatchException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;

/**
 * 소켓 전송 한 건마다 traceId를 새로 만들어 로그(MDC)와 오류 프레임에 함께 싣는다. HTTP 요청의 TraceIdFilter와 같은
 * 규칙이며, 클라이언트가 보낸 식별자는 사용하지 않는다.
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class ChatSocketController {
    private final OrderChatService chatService;
    private final ChatSocketSessions sessions;
    private final ChatRealtimeDelivery delivery;

    /**
     * 전송 처리 밖에서 난 예외를 원인별로 나눈다. 프레임 본문·토큰·예외 원문은 로그나 응답에 넣지 않는다.
     *
     * <ul>
     *   <li>본문 변환·검증 실패만 "malformed"(400 INVALID_REQUEST)로 기록한다.
     *   <li>인증 거절은 세션 점검이 연결을 닫으므로 기록·응답하지 않는다. 인증 DB 장애는 클라이언트 잘못이 아니므로
     *       "unavailable"로 기록하고 503 CHAT_SEND_FAILED를 시도한다(장애 중이면 전달되지 않을 수 있다).
     *   <li>그 밖의 예외는 "failed"(503 CHAT_SEND_FAILED)로 기록한다.
     * </ul>
     */
    @MessageExceptionHandler(Exception.class)
    public void failed(Exception exception, @Header("simpSessionId") String socketId) {
        if (exception instanceof AccessDeniedException denied
                && !ChatSocketSessions.AUTH_UNAVAILABLE.equals(denied.getMessage())) return;
        if (!sessions.allowOutbound(socketId, false)) return;
        String traceId = UUID.randomUUID().toString();
        if (isMalformed(exception)) {
            log.warn("Chat frame malformed traceId={}", traceId);
            delivery.error(
                    socketId,
                    new ChatSendError(
                            null,
                            null,
                            HttpStatus.BAD_REQUEST.value(),
                            "INVALID_REQUEST",
                            "메시지 형식을 확인해 주세요.",
                            traceId));
            return;
        }
        if (exception instanceof AccessDeniedException) {
            log.warn("Chat send unavailable traceId={} reason=auth-unavailable", traceId);
        } else {
            log.error(
                    "Chat send failed traceId={} type={}",
                    traceId,
                    exception.getClass().getName());
        }
        delivery.error(socketId, sendFailed(null, null, traceId));
    }

    static boolean isMalformed(Throwable exception) {
        return exception instanceof MessageConversionException
                || exception instanceof MethodArgumentNotValidException
                || exception instanceof MethodArgumentTypeMismatchException
                || exception instanceof NumberFormatException;
    }

    private static ChatSendError sendFailed(String orderId, String clientMessageId, String traceId) {
        return new ChatSendError(
                orderId,
                clientMessageId,
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                "CHAT_SEND_FAILED",
                "저장 결과를 다시 확인해 주세요.",
                traceId);
    }

    @MessageMapping("/orders/{orderId}/chat/messages")
    public void send(
            @DestinationVariable String orderId,
            SendChatMessageRequest request,
            @Header("simpSessionId") String socketId) {
        var identity = sessions.requireValid(socketId);
        String traceId = UUID.randomUUID().toString();
        String clientMessageId = request == null ? null : request.clientMessageId();
        try (var ignored = MDC.putCloseable("traceId", traceId)) {
            try {
                var result = chatService.send(identity.memberId(), Long.parseLong(orderId), request);
                if (!result.created()) delivery.acknowledge(socketId, result.message());
            } catch (NumberFormatException malformedOrderId) {
                log.warn("Chat frame malformed traceId={}", traceId);
                delivery.error(
                        socketId,
                        new ChatSendError(
                                null,
                                clientMessageId,
                                HttpStatus.BAD_REQUEST.value(),
                                "INVALID_REQUEST",
                                "메시지 형식을 확인해 주세요.",
                                traceId));
            } catch (BusinessException failure) {
                delivery.error(
                        socketId,
                        new ChatSendError(
                                orderId,
                                clientMessageId,
                                failure.status().value(),
                                failure.code(),
                                failure.getMessage(),
                                traceId));
            } catch (RuntimeException failure) {
                log.error(
                        "Chat send failed traceId={} type={}",
                        traceId,
                        failure.getClass().getName());
                delivery.error(socketId, sendFailed(orderId, clientMessageId, traceId));
            }
        }
    }
}
