package com.example.lancerpick.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.support.IntegrationTest;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 실제 Security 필터 → AdminCategoryController → Service → MySQL 검사.
 * 공유 테스트 DB의 기존 카테고리는 건드리지 않고, 이 테스트가 만든 접두사 카테고리·회원·상품만 정리한다.
 */
@IntegrationTest
@AutoConfigureMockMvc
class AdminCategoryApiIntegrationTests {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    record TestMember(Long memberId) implements AuthenticatedMember {}

    long admin, user;
    String prefix;

    @BeforeEach
    void fixtures() {
        admin = member("ADMIN");
        user = member("USER");
        prefix = "cat-admin-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void cleanup() {
        jdbc.update(
                "DELETE FROM products WHERE category_id IN (SELECT id FROM (SELECT id FROM categories WHERE name LIKE ?) t)",
                prefix + "%");
        jdbc.update("DELETE FROM categories WHERE name LIKE ?", prefix + "%");
        jdbc.update("DELETE FROM members WHERE id IN (?,?)", admin, user);
    }

    // ---------- 권한 ----------

    @Test
    void anonymousIs401AndNormalUserIs403AndNothingIsCreated() throws Exception {
        mvc.perform(get("/api/admin/categories")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/categories").with(as(user, "ROLE_USER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        write(post("/api/admin/categories"), user, "ROLE_USER", body(prefix + "-x", 1))
                .andExpect(status().isForbidden());
        assertThat(count(prefix + "%")).isZero();
    }

    @Test
    void sessionStillSaysAdminButDbRoleWasRemovedIs403() throws Exception {
        jdbc.update("UPDATE members SET role='USER' WHERE id=?", admin);
        create(prefix + "-x", 1)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertThat(count(prefix + "%")).isZero();
    }

    @Test
    void writeWithoutCsrfIsForbidden() throws Exception {
        mvc.perform(post("/api/admin/categories")
                        .with(as(admin, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(prefix + "-x", 1)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        assertThat(count(prefix + "%")).isZero();
    }

    // ---------- 등록·목록 ----------

    @Test
    void createTrimsNameAndListShowsProductCountInDisplayOrder() throws Exception {
        create("  " + prefix + "-later  ", 9001)
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.name").value(prefix + "-later"))
                .andExpect(jsonPath("$.displayOrder").value(9001))
                .andExpect(jsonPath("$.productCount").value(0));
        create(prefix + "-first", 9000).andExpect(status().isCreated());
        long first = id(prefix + "-first");
        product(first);
        product(first);

        mvc.perform(get("/api/admin/categories").with(as(admin, "ROLE_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[?(@.name == '" + prefix + "-first')].productCount")
                        .value(2))
                .andExpect(jsonPath("$[?(@.name == '" + prefix + "-later')].productCount")
                        .value(0))
                .andExpect(jsonPath("$[?(@.name == '" + prefix + "-first')].id").value(Long.toString(first)));

        // 공개 API에도 같은 순서로 바로 보인다.
        String publicBody =
                mvc.perform(get("/api/categories")).andReturn().getResponse().getContentAsString();
        assertThat(publicBody.indexOf(prefix + "-first")).isLessThan(publicBody.indexOf(prefix + "-later"));
    }

    @Test
    void duplicateNameIs409IncludingCaseOnlyDifference() throws Exception {
        create(prefix + "-dup", 1).andExpect(status().isCreated());
        create(prefix + "-dup", 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_DUPLICATE"));
        create(prefix.toUpperCase() + "-DUP", 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_DUPLICATE"));
        assertThat(count(prefix + "%")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"name\":\"   \",\"displayOrder\":1}",
                "{\"name\":\"줄\\n바꿈\",\"displayOrder\":1}",
                "{\"name\":\"ok\",\"displayOrder\":-1}",
                "{\"name\":\"ok\",\"displayOrder\":10000}",
                "{\"name\":\"ok\",\"displayOrder\":\"1\"}",
                "{\"name\":\"ok\",\"displayOrder\":1.5}",
                "{\"name\":1,\"displayOrder\":1}",
                "{\"displayOrder\":1}",
                "{\"name\":\"ok\"}"
            })
    void invalidBodyIs400(String json) throws Exception {
        write(post("/api/admin/categories"), admin, "ROLE_ADMIN", json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void nameLongerThan50Is400() throws Exception {
        create("가".repeat(51), 1).andExpect(status().isBadRequest());
        create(prefix + "가".repeat(50 - prefix.length()), 1).andExpect(status().isCreated());
    }

    // ---------- 수정 ----------

    @Test
    void updateChangesNameAndOrderAndKeepsProducts() throws Exception {
        create(prefix + "-old", 1).andExpect(status().isCreated());
        long category = id(prefix + "-old");
        product(category);

        update(category, prefix + "-new", 7)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(Long.toString(category)))
                .andExpect(jsonPath("$.name").value(prefix + "-new"))
                .andExpect(jsonPath("$.displayOrder").value(7))
                .andExpect(jsonPath("$.productCount").value(1));
        assertThat(jdbc.queryForObject("SELECT name FROM categories WHERE id=?", String.class, category))
                .isEqualTo(prefix + "-new");
        // 자기 자신의 이름은 중복이 아니다(순서만 바꾸기).
        update(category, prefix + "-new", 8).andExpect(status().isOk());
    }

    @Test
    void updateToOtherCategoryNameIs409AndMissingIs404() throws Exception {
        create(prefix + "-a", 1).andExpect(status().isCreated());
        create(prefix + "-b", 2).andExpect(status().isCreated());
        update(id(prefix + "-b"), prefix + "-a", 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_DUPLICATE"));
        assertThat(count(prefix + "-b")).isEqualTo(1);
        update(999_999_999_999L, prefix + "-z", 1)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "9223372036854775808"})
    void invalidIdIs400(String id) throws Exception {
        write(patch("/api/admin/categories/" + id), admin, "ROLE_ADMIN", body(prefix + "-x", 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(delete("/api/admin/categories/" + id)
                        .with(as(admin, "ROLE_ADMIN"))
                        .with(csrf()))
                .andExpect(status().isBadRequest());
    }

    // ---------- 삭제 ----------

    @Test
    void deleteWithoutProductsRemovesRow() throws Exception {
        create(prefix + "-empty", 1).andExpect(status().isCreated());
        long category = id(prefix + "-empty");
        remove(category).andExpect(status().isNoContent());
        assertThat(count(prefix + "-empty")).isZero();
        remove(category).andExpect(status().isNotFound());
    }

    @Test
    void deleteWithAnyProductIncludingHiddenIs409AndKeepsRow() throws Exception {
        create(prefix + "-used", 1).andExpect(status().isCreated());
        long category = id(prefix + "-used");
        long product = product(category);
        jdbc.update("UPDATE products SET is_hidden=TRUE, sale_status='STOPPED' WHERE id=?", product);

        remove(category)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"));
        assertThat(count(prefix + "-used")).isEqualTo(1);
    }

    // ---------- 도움 함수 ----------

    private ResultActions create(String name, int order) throws Exception {
        return write(post("/api/admin/categories"), admin, "ROLE_ADMIN", body(name, order));
    }

    private ResultActions update(long id, String name, int order) throws Exception {
        return write(patch("/api/admin/categories/" + id), admin, "ROLE_ADMIN", body(name, order));
    }

    private ResultActions remove(long id) throws Exception {
        return mvc.perform(delete("/api/admin/categories/" + id)
                .with(as(admin, "ROLE_ADMIN"))
                .with(csrf()));
    }

    private ResultActions write(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            long memberId,
            String role,
            String json)
            throws Exception {
        return mvc.perform(request.with(as(memberId, role))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static String body(String name, int order) {
        return "{\"name\":\"" + name + "\",\"displayOrder\":" + order + "}";
    }

    private static RequestPostProcessor as(long memberId, String role) {
        var principal = new TestMember(memberId);
        return authentication(
                new UsernamePasswordAuthenticationToken(principal, null, AuthorityUtils.createAuthorityList(role)));
    }

    private long id(String name) {
        return jdbc.queryForObject("SELECT id FROM categories WHERE name=?", Long.class, name);
    }

    private long count(String pattern) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE name LIKE ?", Long.class, pattern);
    }

    private long member(String role) {
        return insert(
                "INSERT INTO members(email,password_hash,display_name,role,created_at,updated_at) VALUES (?,'fixture',?,?,?,?)",
                UUID.randomUUID() + "@cat-it.test",
                role.equals("ADMIN") ? "카테고리관리자" : "카테고리회원",
                role,
                AT,
                AT);
    }

    private long product(long category) {
        return insert("""
                INSERT INTO products(seller_id,category_id,title,description,scope_description,preparation_description,
                    price,duration_days,sale_status,is_hidden,created_at,updated_at)
                VALUES (?,?,'카테고리 상품','설명','범위','준비',100000,3,'ON_SALE',FALSE,?,?)
                """, user, category, AT, AT);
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
