package com.example.lancerpick.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.example.lancerpick.auth.service.MemberAuthVersionLookup;
import com.example.lancerpick.chat.dto.SendChatMessageRequest;
import com.example.lancerpick.chat.realtime.ChatSocketSessions;
import com.example.lancerpick.chat.service.OrderChatReadService;
import com.example.lancerpick.chat.service.OrderChatService;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.repository.MemberRepository;
import com.example.lancerpick.notification.entity.OutboxEvent;
import com.example.lancerpick.notification.repository.OutboxEventRepository;
import com.example.lancerpick.notification.service.OrderEventPublisher;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderHistory;
import com.example.lancerpick.order.repository.OrderHistoryRepository;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.support.IntegrationTest;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 임시 MySQL·실제 HTTP 로그인 쿠키·네이티브 WebSocket으로 커밋 전달과 세션 폐기를 검증한다. */
@IntegrationTest
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "lancerpick.chat.session-check-ms=100",
            "lancerpick.notifications.dispatch-enabled=true",
            "lancerpick.notifications.dispatch-delay-ms=60000"
        })
class OrderChatWebSocketIntegrationTests {
    @Value("${local.server.port}")
    int port;

    @Autowired
    MemberRepository members;

    @Autowired
    OrderRepository orders;

    @Autowired
    PasswordEncoder passwords;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    OrderChatService chat;

    @Autowired
    OrderChatReadService readService;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    OrderEventPublisher orderEvents;

    @Autowired
    OutboxEventRepository outbox;

    @Autowired
    OrderHistoryRepository histories;

    @Autowired
    ChatSocketSessions sessions;

    @MockitoSpyBean
    MemberAuthVersionLookup authVersions;

    long buyerId, sellerId, outsiderId, productId, categoryId, orderId;
    String buyerEmail, sellerEmail, outsiderEmail;
    static final String PASSWORD = "ChatTest123!";
    final List<SocketClient> sockets = new ArrayList<>();
    final List<HttpClient> clients = new ArrayList<>();

    @BeforeEach
    void fixture() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1).truncatedTo(ChronoUnit.MICROS);
        String hash = passwords.encode(PASSWORD);
        buyerEmail = UUID.randomUUID() + "@socket.test";
        sellerEmail = UUID.randomUUID() + "@socket.test";
        outsiderEmail = UUID.randomUUID() + "@socket.test";
        buyerId = members.saveAndFlush(Member.create(buyerEmail, hash, "구매자", now))
                .getId();
        sellerId = members.saveAndFlush(Member.create(sellerEmail, hash, "판매자", now))
                .getId();
        outsiderId = members.saveAndFlush(Member.create(outsiderEmail, hash, "다른 회원", now))
                .getId();
        String category = "socket-" + UUID.randomUUID();
        jdbc.update("INSERT INTO categories(name,display_order) VALUES (?,0)", category);
        categoryId = jdbc.queryForObject("SELECT id FROM categories WHERE name=?", Long.class, category);
        jdbc.update(
                "INSERT INTO"
                        + " products(seller_id,category_id,title,description,scope_description,preparation_description,price,duration_days,created_at,updated_at)"
                        + " VALUES (?,?,'상품','설명','범위','준비',10000,1,?,?)",
                sellerId,
                categoryId,
                now,
                now);
        productId = jdbc.queryForObject("SELECT id FROM products WHERE seller_id=?", Long.class, sellerId);
        orderId = orders.saveAndFlush(Order.create(buyerId, sellerId, productId, UUID.randomUUID(), 10000L, 1, now))
                .getId();
    }

    @AfterEach
    void cleanup() {
        for (SocketClient socket : sockets) socket.socket.abort();
        for (HttpClient client : clients) client.close();
        jdbc.update("DELETE FROM order_chat_reads WHERE order_id=?", orderId);
        jdbc.update("DELETE FROM order_chat_messages WHERE order_id=?", orderId);
        jdbc.update("DELETE FROM notifications WHERE order_id=?", orderId);
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_type='ORDER' AND aggregate_id=?", orderId);
        jdbc.update("DELETE FROM order_histories WHERE order_id=?", orderId);
        jdbc.update("DELETE FROM orders WHERE id=?", orderId);
        jdbc.update("DELETE FROM products WHERE id=?", productId);
        jdbc.update("DELETE FROM categories WHERE id=?", categoryId);
        jdbc.update("DELETE FROM member_sanctions WHERE member_id IN (?,?,?)", buyerId, sellerId, outsiderId);
        jdbc.update("DELETE FROM members WHERE id IN (?,?,?)", buyerId, sellerId, outsiderId);
    }

    @Test
    void orderAndNotificationUpdatesReachOnlyParticipantsAfterTheirOwnCommits() throws Exception {
        SocketClient buyer = subscribeLive(connect(login(buyerEmail), buyerId));
        SocketClient seller = subscribeLive(connect(login(sellerEmail), sellerId));
        SocketClient outsider = subscribeLive(connect(login(outsiderEmail), outsiderId));
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            publishOrderChange();
            status.setRollbackOnly();
        });
        assertThat(buyer.frames.poll(400, TimeUnit.MILLISECONDS)).isNull();
        assertThat(seller.frames.poll()).isNull();

        tx.executeWithoutResult(status -> {
            // 이전 항목이 한 배치를 채워도 방금 커밋된 주문 알림부터 처리할 수 있다.
            var earlier = LocalDateTime.now(ZoneOffset.UTC).minusDays(1);
            for (int index = 0; index < 100; index++)
                outbox.save(OutboxEvent.pending("OLDER_TEST_ITEM", 1, "ORDER", orderId, "{}", earlier));
            publishOrderChange();
        });
        assertThat(buyer.await("MESSAGE"))
                .contains(
                        "destination:/user/queue/live-updates",
                        "\"orderIds\":[\"" + orderId + "\"]",
                        "\"notifications\":false");
        // 주기 실행보다 먼저 자동 전달된다. 주문과 알림 신호는 한 프레임에 합쳐질 수 있다.
        var sellerFrame = seller.await("MESSAGE");
        assertThat(sellerFrame).contains("\"orderIds\":[\"" + orderId + "\"]");
        if (!sellerFrame.contains("\"notifications\":true"))
            assertThat(seller.await("MESSAGE")).contains("\"orderIds\":[]", "\"notifications\":true");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM notifications WHERE order_id=? AND recipient_id=?",
                        Long.class,
                        orderId,
                        sellerId))
                .isEqualTo(1);
        assertThat(outsider.frames.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(buyer.frames.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void authenticationDatabaseFailurePausesDeliveryAndRecoversOnTheSameSocket() throws Exception {
        SocketClient buyer = subscribeLive(connect(login(buyerEmail), buyerId));
        doThrow(new IllegalStateException("temporary auth lookup failure"))
                .when(authVersions)
                .currentAuthVersions(anySet());
        try {
            sessions.reapExpired();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> publishOrderChange());
            assertThat(buyer.frames.poll(500, TimeUnit.MILLISECONDS)).isNull();
            assertThat(buyer.closed).isNotDone();
        } finally {
            doCallRealMethod().when(authVersions).currentAuthVersions(anySet());
        }

        assertThat(buyer.await("MESSAGE"))
                .contains("destination:/user/queue/live-updates", "\"authorizationRestored\":true");
        buyer.send(Long.MAX_VALUE, UUID.randomUUID().toString(), "장애 복구 후 기존 소켓 확인");
        assertThat(buyer.await("MESSAGE")).contains("RESOURCE_NOT_FOUND");
    }

    @Test
    void newMessagesAndOtherDeviceReadsRefreshTheBadgeOnlyWhenTheReadPositionMoves() throws Exception {
        HttpClient buyerTab = login(buyerEmail), buyerPhone = login(buyerEmail), seller = login(sellerEmail);
        SocketClient tab = subscribeLive(connect(buyerTab, buyerId));
        SocketClient phone = subscribeLive(connect(buyerPhone, buyerId));
        SocketClient sellerSocket = subscribeLive(connect(seller, sellerId));
        SocketClient outsider = subscribeLive(connect(login(outsiderEmail), outsiderId));

        assertThat(post(
                                seller,
                                messagesPath(),
                                Map.of("clientMessageId", UUID.randomUUID().toString(), "content", "새 메시지"))
                        .statusCode())
                .isEqualTo(201);
        // 새 메시지는 두 참여자의 모든 소켓에 배지 갱신 신호를 남긴다. 주문·알림 갱신은 섞지 않는다.
        for (SocketClient socket : List.of(tab, phone, sellerSocket))
            assertThat(nextLive(socket, 8_000))
                    .contains("\"chats\":true", "\"notifications\":false", "\"orderIds\":[]");
        assertThat(nextLive(outsider, 400)).isNull();

        assertThat(put(buyerTab, readPath(), Map.of("sequence", "1")).statusCode())
                .isEqualTo(204);
        // 같은 회원의 모든 소켓(읽은 탭 포함)이 받는다. 상대방의 배지는 내 읽음 처리로 바뀌지 않는다.
        assertThat(nextLive(phone, 8_000)).contains("\"chats\":true");
        assertThat(nextLive(tab, 8_000)).contains("\"chats\":true");
        assertThat(nextLive(sellerSocket, 400)).isNull();

        // 위치가 그대로인 재요청은 행을 바꾸지 않으므로 신호도 만들지 않는다.
        assertThat(put(buyerPhone, readPath(), Map.of("sequence", "1")).statusCode())
                .isEqualTo(204);
        assertThat(nextLive(tab, 400)).isNull();
        assertThat(nextLive(phone, 100)).isNull();
    }

    @Test
    void readRowRecoveryReachesTheReadersOtherSocketsAfterCommitAndRollbackSendsNothing() throws Exception {
        HttpClient buyerTab = login(buyerEmail), buyerPhone = login(buyerEmail), seller = login(sellerEmail);
        SocketClient tab = subscribeLive(connect(buyerTab, buyerId));
        SocketClient phone = subscribeLive(connect(buyerPhone, buyerId));
        SocketClient sellerSocket = subscribeLive(connect(seller, sellerId));
        assertThat(post(
                                buyerTab,
                                messagesPath(),
                                Map.of("clientMessageId", UUID.randomUUID().toString(), "content", "내 메시지"))
                        .statusCode())
                .isEqualTo(201);
        for (SocketClient socket : List.of(tab, phone, sellerSocket))
            assertThat(nextLive(socket, 8_000)).contains("\"chats\":true");

        // 구버전 서버가 읽음 행 없이 저장한 상황. 롤백된 복구는 신호를 남기지 않는다.
        jdbc.update("DELETE FROM order_chat_reads WHERE order_id=?", orderId);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            readService.markRead(buyerId, orderId, "1");
            status.setRollbackOnly();
        });
        assertThat(nextLive(phone, 500)).isNull();

        // 본인 마지막 메시지까지 읽으면 위치는 그대로지만 안 읽음 → 읽음으로 바뀌므로 다른 기기에 알린다.
        assertThat(put(buyerTab, readPath(), Map.of("sequence", "1")).statusCode())
                .isEqualTo(204);
        assertThat(nextLive(phone, 8_000)).contains("\"chats\":true");
        assertThat(nextLive(tab, 8_000)).contains("\"chats\":true");
        assertThat(nextLive(sellerSocket, 400)).as("판매자는 여전히 안 읽음").isNull();

        assertThat(put(buyerPhone, readPath(), Map.of("sequence", "1")).statusCode())
                .isEqualTo(204);
        assertThat(nextLive(tab, 400)).isNull();
        assertThat(nextLive(phone, 100)).isNull();
    }

    /** 채팅 구독 프레임은 건너뛰고 실시간 갱신 프레임만 기다린다. 시간 안에 없으면 null. */
    private String nextLive(SocketClient socket, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return null;
            String frame = socket.frames.poll(remaining, TimeUnit.NANOSECONDS);
            if (frame == null) return null;
            if (frame.contains("destination:/user/queue/live-updates")) return frame;
        }
    }

    private void publishOrderChange() {
        var order = orders.findById(orderId).orElseThrow();
        var at = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        orderEvents.publish(order, histories.saveAndFlush(OrderHistory.created(orderId, buyerId, at)));
    }

    private SocketClient subscribeLive(SocketClient socket) throws Exception {
        socket.frame("SUBSCRIBE\nid:live\ndestination:/user/queue/live-updates\n\n");
        socket.send(Long.MAX_VALUE, UUID.randomUUID().toString(), "실시간 갱신 구독 확인");
        assertThat(socket.await("MESSAGE")).contains("RESOURCE_NOT_FOUND");
        return socket;
    }

    @Test
    void restAndSocketSendReachBothParticipantsAndReplayKeepsOneRow() throws Exception {
        HttpClient buyer = login(buyerEmail), seller = login(sellerEmail);
        SocketClient buyerSocket = connect(buyer, buyerId), sellerSocket = connect(seller, sellerId);
        String firstKey = UUID.randomUUID().toString();
        assertThat(post(buyer, messagesPath(), Map.of("clientMessageId", firstKey, "content", "HTTP에서 전송"))
                        .statusCode())
                .isEqualTo(201);
        assertMessage(buyerSocket, firstKey, "1");
        assertMessage(sellerSocket, firstKey, "1");
        String nextKey = UUID.randomUUID().toString();
        sellerSocket.send(orderId, nextKey, "소켓에서 전송 😀");
        assertMessage(buyerSocket, nextKey, "2");
        assertMessage(sellerSocket, nextKey, "2");
        sellerSocket.send(orderId, nextKey, "소켓에서 전송 😀");
        assertMessage(sellerSocket, nextKey, "2");
        assertThat(count()).isEqualTo(2);
        assertThat(buyerSocket.frames.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void rollbackIsNotDeliveredAndHttpCursorRecoversMessagesWithoutSocket() throws Exception {
        HttpClient buyer = login(buyerEmail);
        SocketClient socket = connect(buyer, buyerId);
        var transaction = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                    chat.send(
                            buyerId,
                            orderId,
                            new SendChatMessageRequest(UUID.randomUUID().toString(), "롤백 메시지"));
                    throw new IllegalStateException("rollback");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count()).isZero();
        assertThat(socket.frames.poll(300, TimeUnit.MILLISECONDS)).isNull();
        socket.socket.abort();
        String key = UUID.randomUUID().toString();
        chat.send(sellerId, orderId, new SendChatMessageRequest(key, "연결 중단 중 저장"));
        var response = get(buyer, messagesPath() + "?afterSequence=0");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json.readTree(response.body())
                        .path("items")
                        .get(0)
                        .path("clientMessageId")
                        .asText())
                .isEqualTo(key);
        assertThat(json.readTree(response.body()).path("lastSequence").asText()).isEqualTo("1");
    }

    @Test
    void rejectsAnonymousCrossOriginInvalidCsrfAndAccountMismatch() throws Exception {
        HttpClient anonymous = httpClient();
        assertThatThrownBy(() -> rawSocket(anonymous, "http://localhost:" + port))
                .hasCauseInstanceOf(java.net.http.WebSocketHandshakeException.class);
        HttpClient buyer = login(buyerEmail);
        assertThatThrownBy(() -> rawSocket(buyer, "https://foreign.invalid"))
                .hasCauseInstanceOf(java.net.http.WebSocketHandshakeException.class);
        SocketClient csrfInvalid = rawSocket(buyer, "http://localhost:" + port);
        csrfInvalid.frame("CONNECT\naccept-version:1.2\nhost:localhost\nX-CSRF-TOKEN:invalid\nX-Chat-Member-Id:"
                + buyerId
                + "\n\n");
        assertThat(csrfInvalid.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403);
        assertThat(csrfInvalid.closeReason).isEqualTo("CSRF_INVALID");
        SocketClient changed = rawSocket(buyer, "http://localhost:" + port);
        JsonNode token = csrf(buyer);
        changed.frame("CONNECT\naccept-version:1.2\nhost:localhost\n"
                + token.path("headerName").asText()
                + ":"
                + token.path("token").asText()
                + "\nX-Chat-Member-Id:"
                + sellerId
                + "\n\n");
        assertThat(changed.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
    }

    @Test
    void defaultDenyDestinationsAndParticipantCheckBlockOtherMembersAndAdmin() throws Exception {
        HttpClient buyer = login(buyerEmail);
        SocketClient forbidden = connect(buyer, buyerId);
        forbidden.frame("SUBSCRIBE\nid:foreign\ndestination:/queue/chat\n\n");
        assertThat(forbidden.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403);
        SocketClient spoof = connect(buyer, buyerId);
        spoof.frame("SEND\ndestination:/queue/chat\ncontent-type:application/json\n\n{}");
        assertThat(spoof.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4403);
        jdbc.update("UPDATE members SET role='ADMIN' WHERE id=?", outsiderId);
        SocketClient admin = connect(login(outsiderEmail), outsiderId);
        admin.send(orderId, UUID.randomUUID().toString(), "참여자 아님");
        // REST 오류와 같은 필드(code·message·fieldErrors·traceId)에 HTTP 상태와 같은 의미의 status를 함께 싣는다.
        assertThat(admin.await("MESSAGE"))
                .contains("\"code\":\"RESOURCE_NOT_FOUND\"", "\"status\":404", "\"fieldErrors\":[]")
                .containsPattern("\"traceId\":\"[0-9a-f-]{36}\"");
        assertThat(count()).isZero();
    }

    @Test
    void closedOrderRejectsNewWritesButAcknowledgesPreviouslyStoredKey() throws Exception {
        SocketClient socket = connect(login(buyerEmail), buyerId);
        String key = UUID.randomUUID().toString();
        socket.send(orderId, key, "종료 전 메시지");
        assertMessage(socket, key, "1");
        jdbc.update(
                "UPDATE orders SET status='CANCELLED', cancelled_at=UTC_TIMESTAMP(6),"
                        + " updated_at=UTC_TIMESTAMP(6) WHERE id=?",
                orderId);
        socket.send(orderId, UUID.randomUUID().toString(), "새 메시지");
        assertThat(socket.await("MESSAGE")).contains("\"code\":\"CHAT_CLOSED\"", "\"status\":409");
        socket.send(orderId, key, "종료 전 메시지");
        assertMessage(socket, key, "1");
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void logoutClosesLiveConnectionBeforeFurtherDelivery() throws Exception {
        HttpClient buyer = login(buyerEmail);
        SocketClient socket = connect(buyer, buyerId);
        assertThat(post(buyer, "/api/auth/logout", Map.of()).statusCode()).isEqualTo(204);
        assertThat(socket.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
        chat.send(
                sellerId, orderId, new SendChatMessageRequest(UUID.randomUUID().toString(), "로그아웃 후"));
        assertThat(socket.frames.poll(250, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void passwordChangeRevokesOtherHttpSessionsSocketButKeepsOtherMember() throws Exception {
        HttpClient first = login(buyerEmail), second = login(buyerEmail), seller = login(sellerEmail);
        SocketClient old = connect(second, buyerId), retained = connect(seller, sellerId);
        assertThat(post(first, "/api/me/password", Map.of("currentPassword", PASSWORD, "newPassword", "Changed123!"))
                        .statusCode())
                .isEqualTo(204);
        assertThat(old.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
        assertThat(get(second, "/api/me").statusCode()).isEqualTo(401);
        String key = UUID.randomUUID().toString();
        retained.send(orderId, key, "다른 회원은 계속 사용");
        assertMessage(retained, key, "1");
        assertThat(old.frames.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    /** 관리자 경로를 거치지 않고 보안 잠금 행만 만든다. 소켓 점검이 DB의 현재 잠금만으로 닫는지 확인하기 위해서다. */
    void securityLock(long memberId, LocalDateTime startsAt, LocalDateTime endsAt) {
        jdbc.update(
                "INSERT INTO member_sanctions(member_id,kind,reason,applied_by,request_key,starts_at,ends_at)"
                        + " VALUES (?,'SECURITY_LOCK','소켓 회귀 테스트',?,?,?,?)",
                memberId,
                outsiderId,
                UUID.randomUUID().toString(),
                startsAt,
                endsAt);
    }

    @Test
    void securityLockClosesOnlyTheLockedMembersSocketOnTheNextCheck() throws Exception {
        SocketClient buyer = connect(login(buyerEmail), buyerId);
        SocketClient seller = connect(login(sellerEmail), sellerId);
        var now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        securityLock(buyerId, now.minusMinutes(1), now.plusDays(1));

        // 여러 회원의 인증 버전을 한 번에 조회하는 배치 점검에서 잠긴 회원만 걸러낸다.
        sessions.reapExpired();
        assertThat(buyer.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
        assertThat(seller.closed).isNotDone();
        String key = UUID.randomUUID().toString();
        seller.send(orderId, key, "잠기지 않은 회원은 계속 사용");
        assertMessage(seller, key, "1");
        assertThat(buyer.frames.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    @Test
    void lockedMembersSendIsClosedWithoutStoringTheMessage() throws Exception {
        // 이 컨텍스트는 점검 주기가 100ms라 전송 시 인증 확인(requireValid)과 주기 점검 중 어느 쪽이 먼저 닫는지 구분하지 않는다.
        // 보장하는 것은 잠긴 회원의 전송이 저장되지 않고 연결이 4401로 끝난다는 점이다.
        SocketClient buyer = connect(login(buyerEmail), buyerId);
        var now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        securityLock(buyerId, now.minusMinutes(1), now.plusDays(1));

        buyer.send(orderId, UUID.randomUUID().toString(), "잠긴 뒤 전송");
        assertThat(buyer.closed.get(5, TimeUnit.SECONDS)).isEqualTo(4401);
        assertThat(count()).isZero();
    }

    @Test
    void expiredOrFutureSecurityLockDoesNotCloseTheSocket() throws Exception {
        var now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        securityLock(buyerId, now.minusDays(2), now.minusDays(1));
        securityLock(buyerId, now.plusDays(1), now.plusDays(2));
        SocketClient buyer = connect(login(buyerEmail), buyerId);

        sessions.reapExpired();
        assertThat(buyer.closed).isNotDone();
        String key = UUID.randomUUID().toString();
        buyer.send(orderId, key, "지난 잠금·예정된 잠금은 막지 않음");
        assertMessage(buyer, key, "1");
    }

    long count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM order_chat_messages WHERE order_id=?", Long.class, orderId);
    }

    String readPath() {
        return "/api/orders/" + orderId + "/chat/read";
    }

    String messagesPath() {
        return "/api/orders/" + orderId + "/chat/messages";
    }

    HttpClient httpClient() {
        var client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        clients.add(client);
        return client;
    }

    HttpClient login(String email) throws Exception {
        HttpClient client = httpClient();
        assertThat(post(client, "/api/auth/login", Map.of("email", email, "password", PASSWORD))
                        .statusCode())
                .isEqualTo(200);
        return client;
    }

    JsonNode csrf(HttpClient client) throws Exception {
        return json.readTree(get(client, "/api/auth/csrf").body());
    }

    HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .GET()
                        .timeout(Duration.ofSeconds(10))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(HttpClient client, String path, Object body) throws Exception {
        return write(client, "POST", path, body);
    }

    HttpResponse<String> put(HttpClient client, String path, Object body) throws Exception {
        return write(client, "PUT", path, body);
    }

    HttpResponse<String> write(HttpClient client, String method, String path, Object body) throws Exception {
        JsonNode token = csrf(client);
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .header(
                                token.path("headerName").asText(),
                                token.path("token").asText())
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    SocketClient rawSocket(HttpClient client, String origin) throws Exception {
        var listener = new SocketClient();
        listener.socket = client.newWebSocketBuilder()
                .header("Origin", origin)
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create("ws://localhost:" + port + "/ws"), listener)
                .get(10, TimeUnit.SECONDS);
        sockets.add(listener);
        return listener;
    }

    SocketClient connect(HttpClient client, long memberId) throws Exception {
        JsonNode token = csrf(client);
        SocketClient socket = rawSocket(client, "http://localhost:" + port);
        socket.frame("CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n"
                + token.path("headerName").asText()
                + ":"
                + token.path("token").asText()
                + "\nX-Chat-Member-Id:"
                + memberId
                + "\n\n");
        assertThat(socket.await("CONNECTED")).startsWith("CONNECTED");
        socket.frame("SUBSCRIBE\nid:messages\ndestination:/user/queue/chat\n\n");
        socket.frame("SUBSCRIBE\nid:errors\ndestination:/user/queue/chat-errors\n\n");
        // 처리 순서 보존과 오류 수신으로 두 구독이 준비된 것을 확인한다. 없는 주문은 저장하지 않는다.
        socket.send(Long.MAX_VALUE, UUID.randomUUID().toString(), "준비 확인");
        assertThat(socket.await("MESSAGE")).contains("RESOURCE_NOT_FOUND");
        return socket;
    }

    void assertMessage(SocketClient socket, String key, String sequence) throws Exception {
        String frame = socket.await("MESSAGE");
        JsonNode body = json.readTree(frame.substring(frame.indexOf("\n\n") + 2));
        assertThat(body.path("clientMessageId").asText()).isEqualTo(key);
        assertThat(body.path("sequence").asText()).isEqualTo(sequence);
        assertThat(body.path("orderId").asText()).isEqualTo(Long.toString(orderId));
    }

    final class SocketClient implements WebSocket.Listener {
        WebSocket socket;
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        String closeReason;
        final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket socket) {
            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            buffer.append(data);
            int end;
            while ((end = buffer.indexOf("\0")) >= 0) {
                String frame = buffer.substring(0, end).stripLeading();
                buffer.delete(0, end + 1);
                if (!frame.isEmpty()) frames.add(frame);
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            closeReason = reason;
            closed.complete(status);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable failure) {
            closed.completeExceptionally(failure);
        }

        void frame(String frame) {
            socket.sendText(frame + "\0", true).join();
        }

        void send(long order, String key, String content) {
            frame("SEND\ndestination:/app/orders/"
                    + order
                    + "/chat/messages\ncontent-type:application/json\n\n"
                    + json.writeValueAsString(Map.of("clientMessageId", key, "content", content)));
        }

        String await(String command) throws Exception {
            String value = frames.poll(8, TimeUnit.SECONDS);
            assertThat(value).as("expected STOMP %s", command).isNotNull().startsWith(command);
            return value;
        }
    }
}
