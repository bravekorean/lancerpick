package com.example.lancerpick.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.lancerpick.chat.dto.SendChatMessageRequest;
import com.example.lancerpick.chat.service.OrderChatReadService;
import com.example.lancerpick.chat.service.OrderChatService;
import com.example.lancerpick.chat.service.OrderChatThreadQueryService;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.repository.MemberRepository;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderSnapshot;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.order.repository.OrderSnapshotRepository;
import com.example.lancerpick.support.IntegrationTest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;

/** 커밋된 데이터로 읽음 위치의 단조 증가·보낸 사람 자동 읽음·안 읽은 대화방 수·동시 요청을 검사한다. */
@IntegrationTest
@AutoConfigureMockMvc
class OrderChatReadIntegrationTests {
    @Autowired
    MemberRepository members;

    @Autowired
    OrderRepository orders;

    @Autowired
    OrderSnapshotRepository snapshots;

    @Autowired
    OrderChatService chat;

    @Autowired
    OrderChatReadService reads;

    @Autowired
    OrderChatThreadQueryService threads;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    long buyer, seller, outsider, category, product, first, second;
    final List<Long> orderIds = new ArrayList<>();

    record Principal(Long memberId) implements AuthenticatedMember {}

    UsernamePasswordAuthenticationToken auth(long memberId) {
        return UsernamePasswordAuthenticationToken.authenticated(new Principal(memberId), null, List.of());
    }

    @BeforeEach
    void fixture() {
        var at = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1).truncatedTo(ChronoUnit.MICROS);
        buyer = member(at);
        seller = member(at);
        outsider = member(at);
        String name = "chat-read-" + UUID.randomUUID();
        jdbc.update("INSERT INTO categories(name,display_order) VALUES (?,0)", name);
        category = jdbc.queryForObject("SELECT id FROM categories WHERE name=?", Long.class, name);
        jdbc.update(
                "INSERT INTO"
                        + " products(seller_id,category_id,title,description,scope_description,preparation_description,price,duration_days,created_at,updated_at)"
                        + " VALUES (?,?,'상품','설명','범위','준비',10000,1,?,?)",
                seller,
                category,
                at,
                at);
        product = jdbc.queryForObject("SELECT id FROM products WHERE seller_id=?", Long.class, seller);
        first = order(at);
        second = order(at);
    }

    long member(LocalDateTime at) {
        return members.saveAndFlush(Member.create(UUID.randomUUID() + "@chat-read.test", "fixture", "회원", at))
                .getId();
    }

    long order(LocalDateTime at) {
        var order = orders.saveAndFlush(Order.create(buyer, seller, product, UUID.randomUUID(), 10000L, 1, at));
        snapshots.saveAndFlush(OrderSnapshot.create(order.getId(), 0L, "상품", "설명", "범위", "준비", "조건", "요구"));
        orderIds.add(order.getId());
        return order.getId();
    }

    @AfterEach
    void cleanup() {
        for (long id : orderIds) {
            jdbc.update("DELETE FROM order_chat_reads WHERE order_id=?", id);
            jdbc.update("DELETE FROM order_chat_messages WHERE order_id=?", id);
            jdbc.update("DELETE FROM order_snapshots WHERE order_id=?", id);
            jdbc.update("DELETE FROM orders WHERE id=?", id);
        }
        jdbc.update("DELETE FROM products WHERE id=?", product);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
        jdbc.update("DELETE FROM members WHERE id IN (?,?,?)", buyer, seller, outsider);
    }

    void send(long sender, long order) {
        chat.send(sender, order, new SendChatMessageRequest(UUID.randomUUID().toString(), "안녕하세요"));
    }

    Long readPosition(long member, long order) {
        return jdbc.query(
                "SELECT last_read_sequence FROM order_chat_reads WHERE member_id=? AND order_id=?",
                rs -> rs.next() ? rs.getLong(1) : null,
                member,
                order);
    }

    boolean hasUnread(long member, long order) {
        return threads.list(member, null, 0, 20).items().stream()
                .filter(item -> item.orderId().equals("" + order))
                .findFirst()
                .orElseThrow()
                .hasUnread();
    }

    @Test
    void senderReadsOwnMessageAndCounterpartCountsRoomsNotMessages() {
        assertThat(reads.unreadCount(buyer).count()).isZero();
        send(buyer, first);
        send(buyer, first);
        send(buyer, second);

        assertThat(reads.unreadCount(buyer).count()).isZero();
        assertThat(readPosition(buyer, first)).isEqualTo(2L);
        assertThat(reads.unreadCount(seller).count()).isEqualTo(2);
        assertThat(hasUnread(seller, first)).isTrue();
        assertThat(hasUnread(buyer, first)).isFalse();

        reads.markRead(seller, first, "1");
        assertThat(reads.unreadCount(seller).count()).isEqualTo(2);
        reads.markRead(seller, first, "2");
        assertThat(reads.unreadCount(seller).count()).isEqualTo(1);
        assertThat(hasUnread(seller, first)).isFalse();

        send(seller, second);
        assertThat(reads.unreadCount(seller).count()).isZero();
        assertThat(reads.unreadCount(buyer).count()).isEqualTo(1);
    }

    @Test
    void readPositionNeverMovesBackAndIsClampedToLastSequence() {
        send(buyer, first);
        send(buyer, first);
        reads.markRead(seller, first, "9223372036854775807");
        assertThat(readPosition(seller, first)).isEqualTo(2L);
        reads.markRead(seller, first, "1");
        assertThat(readPosition(seller, first)).isEqualTo(2L);
        reads.markRead(seller, second, "5");
        assertThat(readPosition(seller, second)).as("메시지가 없는 방은 저장하지 않는다").isNull();
        assertThatThrownBy(() -> reads.markRead(outsider, first, "1"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("주문 대화를 찾을 수 없습니다.");
    }

    @Test
    void concurrentReadsFromSeveralTabsKeepTheHighestPosition() throws Exception {
        for (int i = 0; i < 5; i++) send(buyer, first);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(5)) {
            var futures = new ArrayList<Future<?>>();
            for (int i = 5; i >= 1; i--) {
                String sequence = "" + i;
                futures.add(pool.submit(() -> {
                    gate.await();
                    reads.markRead(seller, first, sequence);
                    return null;
                }));
            }
            gate.countDown();
            for (var future : futures) future.get(30, TimeUnit.SECONDS);
        }
        assertThat(readPosition(seller, first)).isEqualTo(5L);
        assertThat(reads.unreadCount(seller).count()).isZero();
    }

    @Test
    void httpContractRequiresParticipantCsrfAndStringSequence() throws Exception {
        send(buyer, first);
        String path = "/api/orders/" + first + "/chat/read";
        mvc.perform(get("/api/me/order-chats/unread-count")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/order-chats/unread-count").with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.count").value(1));
        mvc.perform(put(path)
                        .with(authentication(auth(seller)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sequence\":\"1\"}"))
                .andExpect(status().isForbidden());
        for (String body : List.of("{\"sequence\":\"-1\"}", "{\"sequence\":\"abc\"}", "{}", "{\"sequence\":\"1e3\"}")) {
            mvc.perform(put(path)
                            .with(authentication(auth(seller)))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        mvc.perform(put(path)
                        .with(authentication(auth(outsider)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sequence\":\"1\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(put(path)
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sequence\":\"1\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/me/order-chats/unread-count").with(authentication(auth(seller))))
                .andExpect(jsonPath("$.count").value(0));
        mvc.perform(get("/api/me/order-chats").with(authentication(auth(seller))))
                .andExpect(jsonPath("$.items[0].hasUnread").value(false));
    }
}
