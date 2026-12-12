package com.example.lancerpick.chat.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.lancerpick.chat.dto.ChatSendError;
import com.example.lancerpick.chat.dto.SendChatMessageRequest;
import com.example.lancerpick.chat.realtime.ChatSocketIdentity;
import com.example.lancerpick.chat.realtime.ChatSocketSessions;
import com.example.lancerpick.chat.service.ChatRealtimeDelivery;
import com.example.lancerpick.chat.service.OrderChatService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.security.access.AccessDeniedException;

/** 장애가 클라이언트 형식 오류("malformed")로 기록·응답되지 않는지 확인한다. */
@ExtendWith(OutputCaptureExtension.class)
class ChatSocketControllerTests {
    private final OrderChatService chat = mock(OrderChatService.class);
    private final ChatSocketSessions sessions = mock(ChatSocketSessions.class);
    private final ChatRealtimeDelivery delivery = mock(ChatRealtimeDelivery.class);
    private final ChatSocketController controller = new ChatSocketController(chat, sessions, delivery);

    ChatSendError deliveredError() {
        var error = ArgumentCaptor.forClass(ChatSendError.class);
        verify(delivery).error(eq("socket"), error.capture());
        return error.getValue();
    }

    @Test
    void conversionFailureIsMalformed(CapturedOutput output) {
        when(sessions.allowOutbound("socket", false)).thenReturn(true);
        controller.failed(new MessageConversionException("secret-body"), "socket");

        assertThat(deliveredError().code()).isEqualTo("INVALID_REQUEST");
        assertThat(output).contains("Chat frame malformed").doesNotContain("secret-body");
    }

    @Test
    void authenticationDatabaseOutageIsNotMalformed(CapturedOutput output) {
        when(sessions.allowOutbound("socket", false)).thenReturn(true);
        controller.failed(new AccessDeniedException(ChatSocketSessions.AUTH_UNAVAILABLE), "socket");

        var error = deliveredError();
        assertThat(error.status()).isEqualTo(503);
        assertThat(error.code()).isEqualTo("CHAT_SEND_FAILED");
        assertThat(output)
                .contains("Chat send unavailable")
                .contains("reason=auth-unavailable")
                .doesNotContain("malformed");
    }

    @Test
    void authenticationRejectionIsLeftToSessionClose(CapturedOutput output) {
        controller.failed(new AccessDeniedException("AUTHENTICATION_REQUIRED"), "socket");

        verify(delivery, never()).error(anyString(), any());
        assertThat(output).doesNotContain("Chat frame malformed").doesNotContain("Chat send");
    }

    @Test
    void unexpectedFailureIsReportedAsSendFailure(CapturedOutput output) {
        when(sessions.allowOutbound("socket", false)).thenReturn(true);
        controller.failed(new IllegalStateException("secret-detail"), "socket");

        assertThat(deliveredError().code()).isEqualTo("CHAT_SEND_FAILED");
        assertThat(output)
                .contains("Chat send failed")
                .contains("java.lang.IllegalStateException")
                .doesNotContain("secret-detail")
                .doesNotContain("malformed");
    }

    @Test
    void nonNumericOrderIdIsMalformedNotAServerFailure(CapturedOutput output) {
        when(sessions.requireValid("socket")).thenReturn(new ChatSocketIdentity(7L, 1L, "name"));
        controller.send("abc", new SendChatMessageRequest(UUID.randomUUID().toString(), "안녕하세요"), "socket");

        assertThat(deliveredError().code()).isEqualTo("INVALID_REQUEST");
        verify(chat, never()).send(any(Long.class), any(Long.class), any());
        assertThat(output).contains("Chat frame malformed").doesNotContain("Chat send failed");
    }
}
