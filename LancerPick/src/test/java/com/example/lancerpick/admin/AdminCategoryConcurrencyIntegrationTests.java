package com.example.lancerpick.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.lancerpick.admin.service.AdminCategoryService;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.support.IntegrationTest;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 카테고리 삭제와 상품 등록·수정의 실제 MySQL 잠금 경합.
 * 한쪽 트랜잭션을 별도 JDBC 연결로 열어 둔 채 다른 쪽 요청이 잠금 대기에 들어간 것을 확인한 뒤 커밋한다.
 * 상품 쪽이 카테고리를 공유 잠금하지 않으면 FK 위반이 500으로 새어 나온다.
 */
@IntegrationTest
@AutoConfigureMockMvc
class AdminCategoryConcurrencyIntegrationTests {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    AdminCategoryService categories;

    record TestMember(Long memberId) implements AuthenticatedMember {}

    final ExecutorService executor = Executors.newSingleThreadExecutor();
    long admin, seller, kept, target;
    String prefix;

    @BeforeEach
    void fixtures() {
        prefix = "cat-race-" + UUID.randomUUID().toString().substring(0, 8);
        admin = member("ADMIN");
        seller = member("USER");
        jdbc.update(
                "INSERT INTO seller_profiles(member_id,introduction,specialty,created_at,updated_at) VALUES (?,'소개','분야',?,?)",
                seller,
                AT,
                AT);
        kept = insert("INSERT INTO categories(name,display_order) VALUES (?,0)", prefix + "-kept");
        target = insert("INSERT INTO categories(name,display_order) VALUES (?,0)", prefix + "-target");
    }

    @AfterEach
    void cleanup() {
        executor.shutdownNow();
        jdbc.update("DELETE FROM products WHERE seller_id=?", seller);
        jdbc.update("DELETE FROM categories WHERE name LIKE ?", prefix + "%");
        jdbc.update("DELETE FROM seller_profiles WHERE member_id=?", seller);
        jdbc.update("DELETE FROM members WHERE id IN (?,?)", admin, seller);
    }

    @Test
    void productCreateWaitsForCommittedCategoryDeleteAndGets400Not500() throws Exception {
        try (Connection deleting = dataSource.getConnection()) {
            deleting.setAutoCommit(false);
            // 관리자 삭제와 같은 순서: 카테고리 행 FOR UPDATE → 삭제(아직 커밋 안 함)
            try (var statement = deleting.createStatement()) {
                statement.executeQuery("SELECT id FROM categories WHERE id=" + target + " FOR UPDATE");
                statement.executeUpdate("DELETE FROM categories WHERE id=" + target);
            }
            Future<MvcResult> create = executor.submit(() -> mvc.perform(post("/api/products")
                            .with(seller())
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(productBody(target)))
                    .andReturn());
            awaitLockWait(create);
            assertThat(create.isDone()).isFalse();
            deleting.commit();

            var response = create.get(10, TimeUnit.SECONDS).getResponse();
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(response.getContentAsString()).contains("VALIDATION_FAILED");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE seller_id=?", Long.class, seller))
                .isZero();
    }

    @Test
    void productMoveToCategoryBeingDeletedWaitsAndGets400AndKeepsOldCategory() throws Exception {
        long product = insert("""
                INSERT INTO products(seller_id,category_id,title,description,scope_description,preparation_description,
                    price,duration_days,sale_status,is_hidden,created_at,updated_at)
                VALUES (?,?,'이동 상품','설명','범위','준비',50000,3,'ON_SALE',FALSE,?,?)
                """, seller, kept, AT, AT);
        try (Connection deleting = dataSource.getConnection()) {
            deleting.setAutoCommit(false);
            try (var statement = deleting.createStatement()) {
                statement.executeQuery("SELECT id FROM categories WHERE id=" + target + " FOR UPDATE");
                statement.executeUpdate("DELETE FROM categories WHERE id=" + target);
            }
            Future<MvcResult> move = executor.submit(() -> mvc.perform(patch("/api/products/" + product)
                            .with(seller())
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"categoryId\":\"" + target + "\",\"expectedVersion\":0}"))
                    .andReturn());
            awaitLockWait(move);
            assertThat(move.isDone()).isFalse();
            deleting.commit();

            var response = move.get(10, TimeUnit.SECONDS).getResponse();
            assertThat(response.getStatus()).isEqualTo(400);
            assertThat(response.getContentAsString()).contains("VALIDATION_FAILED");
        }
        assertThat(jdbc.queryForObject("SELECT category_id FROM products WHERE id=?", Long.class, product))
                .isEqualTo(kept);
    }

    @Test
    void categoryDeleteWaitsForUncommittedProductAndGets409() throws Exception {
        try (Connection creating = dataSource.getConnection()) {
            creating.setAutoCommit(false);
            // 상품 등록과 같은 순서: 카테고리 공유 잠금 → 상품 INSERT(아직 커밋 안 함)
            try (var statement = creating.createStatement()) {
                statement.executeQuery("SELECT id FROM categories WHERE id=" + target + " FOR SHARE");
                statement.executeUpdate("""
                        INSERT INTO products(seller_id,category_id,title,description,scope_description,
                            preparation_description,price,duration_days,sale_status,is_hidden,created_at,updated_at)
                        VALUES (%d,%d,'경합 상품','설명','범위','준비',50000,3,'ON_SALE',FALSE,
                            '2026-12-01 00:00:00','2026-12-01 00:00:00')
                        """.formatted(seller, target));
            }
            CompletableFuture<Void> delete =
                    CompletableFuture.runAsync(() -> categories.delete(admin, Long.toString(target)), executor);
            awaitLockWait(delete);
            assertThat(delete.isDone()).isFalse();
            creating.commit();

            assertThatThrownBy(() -> delete.get(10, TimeUnit.SECONDS))
                    .cause()
                    .isInstanceOf(BusinessException.class)
                    .satisfies(
                            e -> assertThat(((BusinessException) e).errorCode()).isEqualTo(ErrorCode.CATEGORY_IN_USE));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE id=?", Long.class, target))
                .isEqualTo(1);
    }

    /**
     * 다른 요청의 SQL이 실행 중(잠금 대기)이 될 때까지 기다린다(innodb_lock_wait_timeout 5초보다 짧게).
     * 잠금을 쥔 쪽 연결은 문장 사이에서 쉬고 있으므로 실행 중인 카테고리·상품 SQL은 대기 중인 요청뿐이다.
     */
    private void awaitLockWait(Future<?> other) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.processlist"
                            + " WHERE command='Query' AND id<>CONNECTION_ID() AND info IS NOT NULL"
                            + " AND (info LIKE '%categories%' OR info LIKE '%products%')",
                    Long.class);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(20);
        }
        String state = other.isDone() ? "끝남: " + outcome(other) : "진행 중";
        throw new AssertionError("다른 요청이 카테고리 잠금을 기다리지 않았습니다(" + state + ").");
    }

    private static String outcome(Future<?> future) {
        try {
            Object value = future.get();
            return value instanceof MvcResult result
                    ? result.getResponse().getStatus() + " "
                            + result.getResponse().getContentAsString()
                    : String.valueOf(value);
        } catch (Exception e) {
            return e.toString();
        }
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor seller() {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(
                new TestMember(seller), null, AuthorityUtils.createAuthorityList("ROLE_USER")));
    }

    private static String productBody(long category) {
        return "{\"categoryId\":\"" + category
                + "\",\"title\":\"경합 상품\",\"description\":\"설명\",\"scopeDescription\":\"범위\","
                + "\"preparationDescription\":\"준비\",\"priceAmount\":50000,\"durationDays\":3}";
    }

    private long member(String role) {
        return insert(
                "INSERT INTO members(email,password_hash,display_name,role,created_at,updated_at) VALUES (?,'fixture',?,?,?,?)",
                UUID.randomUUID() + "@cat-race.test",
                role.equals("ADMIN") ? "경합관리자" : "경합판매자",
                role,
                AT,
                AT);
    }

    private long insert(String sql, Object... values) {
        var key = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
                    return statement;
                },
                key);
        return key.getKey().longValue();
    }
}
