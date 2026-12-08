package com.example.lancerpick.wallet;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.repository.MemberRepository;
import com.example.lancerpick.support.IntegrationTest;
import com.example.lancerpick.wallet.dto.WalletTopupResponse;
import com.example.lancerpick.wallet.entity.WalletTopupStatus;
import com.example.lancerpick.wallet.gateway.TossPaymentGateway;
import com.example.lancerpick.wallet.gateway.TossPaymentGateway.Payment;
import com.example.lancerpick.wallet.service.TopupApprovalTransactions;
import com.example.lancerpick.wallet.service.WalletInitializationService;
import com.example.lancerpick.wallet.service.WalletTopupApprovalService;
import com.example.lancerpick.wallet.service.WalletTopupService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 여러 트랜잭션을 잇는 명령에서 뒤 단계가 잠금 대기에 실패했을 때의 HTTP 분류.
 *
 * <p>앞 단계가 이미 커밋됐으면 503 {@code RESULT_UNCONFIRMED}(결과 불명), 커밋된 단계가 없으면 409 {@code RESOURCE_BUSY}(반영
 * 안 됨, 재시도 가능)다. 실제 MySQL 행 잠금을 다른 트랜잭션이 쥐게 해서 재현하고, 이 테스트 커넥션의 대기 한도만 2초로 줄인다.
 * 외부 결제 제공자만 대역으로 둔다.
 */
@IntegrationTest
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "lancerpick.wallet.topup-recovery.enabled=true",
            "lancerpick.wallet.topup-recovery.scheduling-enabled=false",
            "lancerpick.wallet.topup-recovery.max-attempts=1"
        })
class MultiStepLockFailureIntegrationTests {
    static final Instant BASE = Instant.parse("2026-11-10T00:00:00Z");
    static final int LOCK_WAIT_SECONDS = 2;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add(
                "spring.datasource.hikari.connection-init-sql",
                () -> "SET SESSION innodb_lock_wait_timeout=" + LOCK_WAIT_SECONDS);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager manager;

    @Autowired
    MemberRepository members;

    @Autowired
    WalletInitializationService wallets;

    @Autowired
    WalletTopupService topups;

    @Autowired
    WalletTopupApprovalService approvals;

    @Autowired
    TopupApprovalTransactions approvalTransactions;

    @MockitoBean
    TossPaymentGateway gateway;

    @MockitoBean
    Clock clock;

    final List<Long> memberIds = new ArrayList<>();
    final ExecutorService pool = Executors.newCachedThreadPool();

    record Principal(Long memberId) implements AuthenticatedMember {}

    @BeforeEach
    void fixture() {
        when(clock.instant()).thenReturn(BASE);
        when(clock.millis()).thenReturn(BASE.toEpochMilli());
    }

    @AfterEach
    void cleanup() throws Exception {
        pool.shutdownNow();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        for (long id : memberIds) jdbc.update("DELETE FROM admin_action_logs WHERE admin_id=?", id);
        for (long id : memberIds) {
            jdbc.update("DELETE FROM wallet_entries WHERE member_id=?", id);
            jdbc.update("DELETE FROM wallet_topups WHERE member_id=?", id);
            jdbc.update("DELETE FROM wallets WHERE member_id=?", id);
            jdbc.update("DELETE FROM members WHERE id=?", id);
        }
    }

    @Test
    void lockFailureAfterPrepareCommitIsResultUnconfirmedAndRetryDoesNotApproveAgain() throws Exception {
        long owner = member(false);
        var topup = topups.create(owner, 50000);
        String key = "payment_" + topup.id();
        var holders = new ArrayList<RowHolder>();
        // 준비(PROCESSING) 커밋 뒤, 외부 승인이 끝난 시점에 다른 트랜잭션이 충전 행을 잡는다.
        // 지급(apply)과 결과 불명 기록(unknown)이 모두 잠금 대기에 실패해 예외가 처리기까지 올라간다.
        when(gateway.confirm(anyString(), anyString(), anyLong(), anyString())).thenAnswer(call -> {
            holders.add(new RowHolder("SELECT id FROM wallet_topups WHERE id=? FOR UPDATE", topup.id()));
            return done(topup, key);
        });
        try {
            confirmOverHttp(owner, topup, key)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().doesNotExist("Retry-After"))
                    .andExpect(jsonPath("$.code").value("RESULT_UNCONFIRMED"))
                    .andExpect(jsonPath("$.traceId").isNotEmpty());
            // 앞 단계(PROCESSING)는 남고, 지급은 반영되지 않았다.
            assertThat(topupStatus(topup)).isEqualTo("PROCESSING");
            assertThat(balance(owner)).isEqualTo(1_000_000);
            assertThat(credits(topup)).isZero();
        } finally {
            for (var holder : holders) holder.close();
        }

        // 같은 요청을 다시 보내도 외부 승인을 다시 실행하지 않고 진행 중 상태를 돌려준다.
        confirmOverHttp(owner, topup, key)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PROCESSING"));
        verify(gateway, times(1)).confirm(anyString(), anyString(), anyLong(), anyString());

        // 재조회 경로로 한 번만 지급된다.
        when(gateway.lookup(key)).thenReturn(done(topup, key));
        assertThat(approvals.reconcile(owner, Long.parseLong(topup.id())).status())
                .isEqualTo(WalletTopupStatus.COMPLETED);
        assertThat(balance(owner)).isEqualTo(1_050_000);
        assertThat(credits(topup)).isEqualTo(1);
    }

    @Test
    void lockFailureBeforeAnyWriteCommitStaysRetryableConflict() throws Exception {
        long owner = member(false);
        var topup = topups.create(owner, 50000);
        String key = "payment_" + topup.id();
        when(gateway.confirm(anyString(), anyString(), anyLong(), anyString())).thenReturn(done(topup, key));
        // 요청 시작 전부터 충전 행을 잡는다. 읽기 전용 조회(get)는 커밋되지만 세지 않고, 첫 쓰기 단계(prepare)가 실패한다.
        try (var ignored = new RowHolder("SELECT id FROM wallet_topups WHERE id=? FOR UPDATE", topup.id())) {
            confirmOverHttp(owner, topup, key)
                    .andExpect(status().isConflict())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(jsonPath("$.code").value("RESOURCE_BUSY"));
        }
        assertThat(topupStatus(topup)).isEqualTo("READY");
        verify(gateway, never()).confirm(anyString(), anyString(), anyLong(), anyString());

        // 잠금이 풀린 뒤 같은 요청은 정상 처리된다.
        confirmOverHttp(owner, topup, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        assertThat(balance(owner)).isEqualTo(1_050_000);
        assertThat(credits(topup)).isEqualTo(1);
    }

    @Test
    void adminRecheckResultSaveLockFailureIsResultUnconfirmedAndSameKeyDoesNotRunAgain() throws Exception {
        long admin = member(true);
        long buyer = member(false);
        var topup = topups.create(buyer, 50000);
        long topupId = Long.parseLong(topup.id());
        String key = "private-payment-" + topupId;
        approvalTransactions.prepare(buyer, topupId, key, topup.tossOrderId(), 50000);
        when(clock.instant()).thenReturn(BASE.plusSeconds(121)); // 수동 재확인 대상이 되도록 오래된 PROCESSING으로 만든다.
        var requestKey = UUID.randomUUID();
        var holders = new ArrayList<RowHolder>();
        // 감사 시작(REQUESTED)과 처리권(claim)이 커밋된 뒤, 충전 행과 감사 행을 다른 트랜잭션이 잡는다.
        // 업무 단계 실패는 서비스가 결과 불명으로 바꾸지만, 결과 저장(audit.complete)의 잠금 실패는 처리기까지 올라간다.
        when(gateway.lookup(key)).thenAnswer(call -> {
            holders.add(new RowHolder("SELECT id FROM wallet_topups WHERE id=? FOR UPDATE", topupId));
            holders.add(new RowHolder(
                    "SELECT id FROM admin_action_logs WHERE request_key=? FOR UPDATE", requestKey.toString()));
            return done(topup, key);
        });
        try {
            recheckOverHttp(admin, topupId, requestKey)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().doesNotExist("Retry-After"))
                    .andExpect(jsonPath("$.code").value("RESULT_UNCONFIRMED"));
            assertThat(auditStatus(requestKey)).isEqualTo("REQUESTED");
            assertThat(credits(topup)).isZero();
        } finally {
            for (var holder : holders) holder.close();
        }

        // 같은 키는 업무를 다시 실행하지 않고 기존 감사 기록을 돌려준다.
        recheckOverHttp(admin, topupId, requestKey)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUESTED"));
        verify(gateway, times(1)).lookup(key);
        assertThat(credits(topup)).isZero();
    }

    /** 다른 트랜잭션이 행을 FOR UPDATE로 잡고 close될 때까지 커밋하지 않는다. */
    final class RowHolder implements AutoCloseable {
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Future<?> done;

        RowHolder(String sql, Object id) throws InterruptedException {
            done = pool.submit(() -> new TransactionTemplate(manager).executeWithoutResult(ignored -> {
                jdbc.queryForList(sql, id);
                locked.countDown();
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).as("행 잠금 획득").isTrue();
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            done.get(30, TimeUnit.SECONDS);
        }
    }

    long member(boolean admin) {
        return new TransactionTemplate(manager).execute(ignored -> {
            var member = members.saveAndFlush(Member.create(
                    UUID.randomUUID() + "@multi-step-lock.test",
                    "fixture",
                    "잠금 검증",
                    LocalDateTime.ofInstant(BASE.minusSeconds(60), ZoneOffset.UTC)));
            memberIds.add(member.getId());
            wallets.initializeForNewMember(member.getId());
            if (admin) jdbc.update("UPDATE members SET role='ADMIN' WHERE id=?", member.getId());
            return member.getId();
        });
    }

    static UsernamePasswordAuthenticationToken auth(long memberId, String role) {
        return UsernamePasswordAuthenticationToken.authenticated(
                new Principal(memberId), null, AuthorityUtils.createAuthorityList("ROLE_" + role));
    }

    ResultActions confirmOverHttp(long owner, WalletTopupResponse topup, String key) throws Exception {
        String body = "{\"paymentKey\":\"" + key + "\",\"orderId\":\"" + topup.tossOrderId() + "\",\"amount\":50000}";
        return mvc.perform(post("/api/me/wallet/topups/" + topup.id() + "/confirm")
                .with(authentication(auth(owner, "USER")))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    ResultActions recheckOverHttp(long admin, long topupId, UUID requestKey) throws Exception {
        return mvc.perform(post("/api/admin/finance/topups/" + topupId + "/recheck")
                .with(authentication(auth(admin, "ADMIN")))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"잠금 실패 확인\",\"requestKey\":\"" + requestKey + "\"}"));
    }

    static Payment done(WalletTopupResponse topup, String key) {
        return new Payment(
                key,
                topup.tossOrderId(),
                50000,
                50000,
                "KRW",
                "DONE",
                OffsetDateTime.ofInstant(BASE.plusSeconds(1), ZoneOffset.UTC));
    }

    String topupStatus(WalletTopupResponse topup) {
        return jdbc.queryForObject("SELECT status FROM wallet_topups WHERE id=?", String.class, topup.id());
    }

    String auditStatus(UUID requestKey) {
        return jdbc.queryForObject(
                "SELECT status FROM admin_action_logs WHERE request_key=?", String.class, requestKey.toString());
    }

    long balance(long owner) {
        return jdbc.queryForObject("SELECT balance FROM wallets WHERE member_id=?", Long.class, owner);
    }

    long credits(WalletTopupResponse topup) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM wallet_entries WHERE topup_id=?", Long.class, topup.id());
    }
}
