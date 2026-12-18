package com.example.lancerpick.product.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.lancerpick.common.file.FileStorage;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.product.service.ProductManagementService;
import com.example.lancerpick.support.IntegrationTest;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
@AutoConfigureMockMvc
@Transactional
class ProductMediaIntegrationTests {
    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    ProductManagementService products;

    @Autowired
    ProductMediaCleanupService cleanup;

    @Autowired
    FileStorage storage;

    @Autowired
    ConcurrencySlots productMediaUploadSlots;

    final JsonMapper json = new JsonMapper();
    long seller;
    long other;
    long admin;
    long category;

    record Principal(Long memberId) implements AuthenticatedMember {}

    @BeforeEach
    void fixture() {
        seller = member("USER");
        other = member("USER");
        admin = member("ADMIN");
        category = insert(
                "INSERT INTO categories(name,display_order) VALUES (?,0)",
                UUID.randomUUID().toString());
        for (long id : new long[] {seller, other})
            jdbc.update(
                    "INSERT INTO seller_profiles(member_id,introduction,specialty,created_at,updated_at) VALUES (?,'소개','분야',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))",
                    id);
    }

    // ---- 도우미 ----

    long member(String role) {
        return insert(
                "INSERT INTO members(email,password_hash,display_name,role,created_at,updated_at) VALUES (?,'fixture','회원',?,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))",
                UUID.randomUUID() + "@test.invalid",
                role);
    }

    Authentication auth(long id) {
        return UsernamePasswordAuthenticationToken.authenticated(
                new Principal(id), null, AuthorityUtils.createAuthorityList("ROLE_USER"));
    }

    MockMultipartHttpServletRequestBuilder upload(String kind, String name, byte[] bytes) {
        var builder = multipart("/api/product-media")
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
        builder.param("kind", kind);
        return builder;
    }

    String uploadAs(long member, String kind, String name, byte[] bytes) throws Exception {
        var result = mvc.perform(upload(kind, name, bytes)
                        .with(authentication(auth(member)))
                        .with(csrf().asHeader())
                        .with(length(bytes.length + 300)))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString())
                .get("id")
                .asString();
    }

    /**
     * 브라우저처럼 Content-Length를 보낸다. MockMvc의 멀티파트 요청은 길이가 비어 있고(-1), 목 요청의 길이는 본문 바이트 수로 정해지므로 같은
     * 길이의 빈 본문을 넣는다. 파일 파트는 별도로 전달돼 영향이 없다.
     */
    static RequestPostProcessor length(long length) {
        return request -> {
            request.setContent(new byte[(int) length]);
            return request;
        };
    }

    String body(String description, String attachmentsJson) {
        return "{\"categoryId\":\"" + category + "\",\"title\":\"사진 상품\",\"description\":"
                + json.writeValueAsString(description)
                + ",\"scopeDescription\":\"범위\",\"preparationDescription\":\"준비\",\"priceAmount\":50000,\"durationDays\":3"
                + (attachmentsJson == null ? "" : ",\"attachmentIds\":" + attachmentsJson) + "}";
    }

    String mediaStatus(String publicId) {
        return jdbc.queryForObject("SELECT status FROM product_media WHERE public_id=?", String.class, publicId);
    }

    static String token(String id) {
        return "[사진:" + id + "]";
    }

    long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
                    return statement;
                },
                keys);
        return keys.getKey().longValue();
    }

    // ---- 업로드 ----

    @Test
    void uploadValidatesContentAndStartsAsOwnerOnlyTemp() throws Exception {
        String image = uploadAs(seller, "IMAGE", "사진.png", MediaInspectorTests.png(40, 30));
        assertThat(mediaStatus(image)).isEqualTo("TEMP");
        // 미연결 사진은 올린 회원과 관리자만 본다.
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"));
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(admin))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(other))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/product-media/" + image)).andExpect(status().isNotFound());

        // 확장자를 바꾼 HTML·SVG는 내용 검사에서 거절된다.
        mvc.perform(upload("IMAGE", "x.png", "<svg onload=alert(1)>".getBytes())
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(400)))
                .andExpect(status().isBadRequest());
        mvc.perform(upload("ATTACHMENT", "x.pdf", "<html>".getBytes())
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(400)))
                .andExpect(status().isBadRequest());
        mvc.perform(upload("VIDEO", "x.png", MediaInspectorTests.png(2, 2))
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(400)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void uploadNeedsLoginAndHeaderCsrfBeforeTakingASlot() throws Exception {
        byte[] png = MediaInspectorTests.png(2, 2);
        mvc.perform(upload("IMAGE", "a.png", png).with(csrf().asHeader()).with(length(400)))
                .andExpect(status().isUnauthorized());
        // 멀티파트에서는 본문 파라미터 CSRF 토큰을 읽지 않는다(헤더만).
        mvc.perform(upload("IMAGE", "a.png", png)
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .with(length(400)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        assertThat(productMediaUploadSlots.available()).isEqualTo(productMediaUploadSlots.capacity());
    }

    @Test
    void uploadLimitFilterRejectsBeforeReadingTheBody() throws Exception {
        byte[] png = MediaInspectorTests.png(2, 2);
        mvc.perform(upload("IMAGE", "a.png", png)
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader()))
                .andExpect(status().isLengthRequired())
                .andExpect(jsonPath("$.code").value("CONTENT_LENGTH_REQUIRED"));
        mvc.perform(upload("IMAGE", "a.png", png)
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(ProductMediaPolicy.REQUEST_MAX_BYTES + 1)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        int held = 0;
        while (productMediaUploadSlots.tryAcquire()) held++;
        try {
            mvc.perform(upload("IMAGE", "a.png", png)
                            .with(authentication(auth(seller)))
                            .with(csrf().asHeader())
                            .with(length(400)))
                    .andExpect(status().isConflict())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(jsonPath("$.code").value("RESOURCE_BUSY"));
        } finally {
            for (int i = 0; i < held; i++) productMediaUploadSlots.release();
        }
        // 성공·실패 요청 뒤 슬롯이 모두 돌아왔다.
        uploadAs(seller, "IMAGE", "a.png", png);
        mvc.perform(upload("IMAGE", "bad.png", "nope".getBytes())
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(400)))
                .andExpect(status().isBadRequest());
        assertThat(productMediaUploadSlots.available()).isEqualTo(productMediaUploadSlots.capacity());
    }

    @Test
    void pendingUploadsPerMemberAreCapped() throws Exception {
        for (int i = 0; i < ProductMediaPolicy.MAX_PENDING_PER_MEMBER; i++)
            jdbc.update(
                    "INSERT INTO product_media(public_id,owner_member_id,kind,status,original_name,content_type,file_size,sha256,created_at,updated_at)"
                            + " VALUES (?,?,'IMAGE','TEMP','a.png','image/png',1,UNHEX(SHA2('x',256)),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))",
                    UUID.randomUUID().toString(),
                    seller);
        mvc.perform(upload("IMAGE", "a.png", MediaInspectorTests.png(2, 2))
                        .with(authentication(auth(seller)))
                        .with(csrf().asHeader())
                        .with(length(400)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEDIA_QUOTA_EXCEEDED"));
    }

    // ---- 글 연결·조회 ----

    @Test
    void createLinksImagesAndAttachmentsAndPublicDetailShowsThem() throws Exception {
        String image = uploadAs(seller, "IMAGE", "사진.png", MediaInspectorTests.png(40, 30));
        String file = uploadAs(seller, "ATTACHMENT", "견적서 최종.pdf", "%PDF-1.7 test".getBytes());
        var created = mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("소개\n" + token(image) + "\n끝", "[\"" + file + "\"]")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attachments[0].id").value(file))
                .andExpect(jsonPath("$.attachments[0].name").value("견적서 최종.pdf"))
                .andReturn();
        String productId = json.readTree(created.getResponse().getContentAsString())
                .get("id")
                .asString();
        assertThat(mediaStatus(image)).isEqualTo("ATTACHED");
        assertThat(mediaStatus(file)).isEqualTo("ATTACHED");

        mvc.perform(get("/api/products/" + productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments[0].id").value(file))
                .andExpect(jsonPath("$.attachments[0].size").value(13));
        // 공개 글의 사진은 누구나. 로컬 응답은 5분 캐시 상한과 보안 헤더를 붙인다.
        mvc.perform(get("/api/product-media/" + image))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, max-age=300"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"));
        mvc.perform(get("/api/products/" + productId + "/attachments/" + file))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/octet-stream"))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"))
                .andExpect(content().bytes("%PDF-1.7 test".getBytes()));
        // 다른 글 번호로는 받을 수 없다.
        mvc.perform(get("/api/products/" + (Long.parseLong(productId) + 1000) + "/attachments/" + file))
                .andExpect(status().isNotFound());

        // 숨김 처리하면 공개 조회는 즉시 404, 작성자·관리자는 계속 본다.
        jdbc.update("UPDATE products SET is_hidden=TRUE WHERE id=?", Long.parseLong(productId));
        mvc.perform(get("/api/product-media/" + image)).andExpect(status().isNotFound());
        mvc.perform(get("/api/products/" + productId + "/attachments/" + file)).andExpect(status().isNotFound());
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(get("/api/products/" + productId + "/attachments/" + file).with(authentication(auth(admin))))
                .andExpect(status().isOk());
    }

    @Test
    void patchKeepsAttachmentsWhenOmittedAndDetachesOnEmptyList() throws Exception {
        String image = uploadAs(seller, "IMAGE", "a.png", MediaInspectorTests.png(4, 4));
        String file = uploadAs(seller, "ATTACHMENT", "a.pdf", "%PDF-1.4".getBytes());
        var product = products.create(seller, json.readTree(body(token(image), "[\"" + file + "\"]")));

        var titleOnly =
                products.patch(seller, product.id(), json.readTree("{\"title\":\"제목만\",\"expectedVersion\":0}"));
        assertThat(titleOnly.attachments()).hasSize(1);
        assertThat(mediaStatus(image)).isEqualTo("ATTACHED");
        assertThat(mediaStatus(file)).isEqualTo("ATTACHED");

        // 첨부만 비우면 버전이 올라가고 파일은 DETACHED(바로 지우지 않음).
        var cleared =
                products.patch(seller, product.id(), json.readTree("{\"attachmentIds\":[],\"expectedVersion\":1}"));
        assertThat(cleared.version()).isEqualTo(2);
        assertThat(cleared.attachments()).isEmpty();
        assertThat(mediaStatus(file)).isEqualTo("DETACHED");

        // 본문에서 사진 줄을 빼면 사진도 DETACHED. 다시 넣으면 되살아난다.
        products.patch(seller, product.id(), json.readTree("{\"description\":\"사진 없음\",\"expectedVersion\":2}"));
        assertThat(mediaStatus(image)).isEqualTo("DETACHED");
        products.patch(
                seller,
                product.id(),
                json.readTree("{\"description\":" + json.writeValueAsString(token(image)) + ",\"expectedVersion\":3}"));
        assertThat(mediaStatus(image)).isEqualTo("ATTACHED");
    }

    @Test
    void thumbnailIsChosenFromBodyImagesAndFallsBackToTheFirstOne() throws Exception {
        String first = uploadAs(seller, "IMAGE", "1.png", MediaInspectorTests.png(4, 4));
        String second = uploadAs(seller, "IMAGE", "2.png", MediaInspectorTests.png(4, 4));
        // 지정하지 않으면 본문 첫 사진.
        var product = products.create(seller, json.readTree(body(token(first) + "\n" + token(second), null)));
        assertThat(product.thumbnailMediaId()).isEqualTo(first);

        // 썸네일만 바꿔도 버전이 오른다. 공개 목록 카드에 그 사진이 나온다.
        var chosen = products.patch(
                seller, product.id(), json.readTree("{\"thumbnailMediaId\":\"" + second + "\",\"expectedVersion\":0}"));
        assertThat(chosen.thumbnailMediaId()).isEqualTo(second);
        assertThat(chosen.version()).isEqualTo(1);
        mvc.perform(get("/api/products").param("keyword", "사진 상품"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].thumbnailMediaId").value(second));
        mvc.perform(get("/api/me/products").with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].thumbnailMediaId").value(second));

        // 본문에 없는 사진은 고를 수 없어 첫 사진으로 돌아가고, 고른 사진을 본문에서 빼도 첫 사진이 된다.
        String other = uploadAs(seller, "IMAGE", "3.png", MediaInspectorTests.png(4, 4));
        var notInBody = products.patch(
                seller, product.id(), json.readTree("{\"thumbnailMediaId\":\"" + other + "\",\"expectedVersion\":1}"));
        assertThat(notInBody.thumbnailMediaId()).isEqualTo(first);
        var removed = products.patch(
                seller,
                product.id(),
                json.readTree(
                        "{\"description\":" + json.writeValueAsString(token(second)) + ",\"expectedVersion\":2}"));
        assertThat(removed.thumbnailMediaId()).isEqualTo(second);
        var noImages = products.patch(
                seller, product.id(), json.readTree("{\"description\":\"사진 없음\",\"expectedVersion\":3}"));
        assertThat(noImages.thumbnailMediaId()).isNull();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> products.patch(
                        seller, product.id(), json.readTree("{\"thumbnailMediaId\":\"x\",\"expectedVersion\":4}")))
                .isInstanceOf(com.example.lancerpick.common.exception.BusinessException.class);
    }

    @ParameterizedTest
    @CsvSource({"true, ON_SALE", "false, STOPPED"})
    void ownerCanViewThumbnailOfUnavailableProduct(boolean hidden, String saleStatus) throws Exception {
        String image = uploadAs(seller, "IMAGE", "thumbnail.png", MediaInspectorTests.png(4, 4));
        var product = products.create(seller, json.readTree(body(token(image), null)));
        jdbc.update(
                "UPDATE products SET is_hidden=?, sale_status=? WHERE id=?",
                hidden,
                saleStatus,
                Long.parseLong(product.id()));

        mvc.perform(get("/api/me/products").with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(product.id()))
                .andExpect(jsonPath("$.items[0].thumbnailMediaId").value(image));
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(seller))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(get("/api/me/products").with(authentication(auth(other))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(other))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/product-media/" + image)).andExpect(status().isNotFound());
    }

    @Test
    void cannotLinkSomeoneElsesOrAnotherProductsOrDeletingMedia() throws Exception {
        String foreign = uploadAs(other, "IMAGE", "a.png", MediaInspectorTests.png(4, 4));
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(token(foreign), null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEDIA_UNAVAILABLE"));

        String mine = uploadAs(seller, "ATTACHMENT", "a.pdf", "%PDF-1.4".getBytes());
        products.create(seller, json.readTree(body("첫 글", "[\"" + mine + "\"]")));
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("둘째 글", "[\"" + mine + "\"]")))
                .andExpect(status().isConflict());

        // 사진 ID를 첨부로 쓸 수 없다.
        String image = uploadAs(seller, "IMAGE", "b.png", MediaInspectorTests.png(4, 4));
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("글", "[\"" + image + "\"]")))
                .andExpect(status().isConflict());

        // 청소 작업이 DELETING으로 확정한 행은 다시 연결되지 않는다.
        jdbc.update("UPDATE product_media SET status='DELETING' WHERE public_id=?", image);
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(token(image), null)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/product-media/" + image).with(authentication(auth(seller))))
                .andExpect(status().isNotFound());
    }

    @Test
    void attachmentIdsAndImageCountAreValidated() throws Exception {
        for (String ids : new String[] {"\"x\"", "[1]", "[\"NOT-A-UUID\"]", "[null]"}) {
            mvc.perform(post("/api/products")
                            .with(authentication(auth(seller)))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body("글", ids)))
                    .andExpect(status().isBadRequest());
        }
        String dup = UUID.randomUUID().toString();
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body("글", "[\"" + dup + "\",\"" + dup + "\"]")))
                .andExpect(status().isBadRequest());
        var many = new StringBuilder();
        for (int i = 0; i <= ProductMediaPolicy.MAX_IMAGES_PER_PRODUCT; i++)
            many.append(token(UUID.randomUUID().toString())).append('\n');
        mvc.perform(post("/api/products")
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(many.toString(), null)))
                .andExpect(status().isBadRequest());
    }

    // ---- 저장소 실패 구분 ----

    /** 첫 put만 지정한 예외로 실패시키는 저장소. 나머지는 실제 로컬 저장소에 위임한다. */
    ProductMediaUploadService uploadsFailingWith(java.io.IOException failure) {
        var failing = new FileStorage() {
            @Override
            public void put(String key, java.nio.file.Path source, long size, String contentType, String cacheControl)
                    throws java.io.IOException {
                throw failure;
            }

            @Override
            public void delete(String key) throws java.io.IOException {
                storage.delete(key);
            }

            @Override
            public java.io.InputStream open(String key) throws java.io.IOException {
                return storage.open(key);
            }

            @Override
            public java.util.Optional<java.net.URI> presignedGet(String key, java.time.Duration ttl) {
                return java.util.Optional.empty();
            }
        };
        return new ProductMediaUploadService(transactions, failing);
    }

    @Autowired
    ProductMediaTransactions transactions;

    /**
     * 연결 끊김이든 S3 오류 응답(재시도 마지막의 503 등)이든 행을 UPLOADING으로 남긴다. 앞선 시도가 늦게 저장돼도 행이 남아 있어 청소가
     * 1시간 뒤 객체와 함께 지운다.
     */
    @Test
    void everyStoreFailureStaysUploadingUntilTheCleanupWindow() throws Exception {
        var file = new MockMultipartFile("file", "a.png", "image/png", MediaInspectorTests.png(4, 4));
        for (var failure :
                new java.io.IOException[] {new java.io.IOException("reset"), new java.io.IOException("503")}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> uploadsFailingWith(failure).upload(seller, "IMAGE", file))
                    .isInstanceOfSatisfying(
                            com.example.lancerpick.common.exception.BusinessException.class,
                            e -> assertThat(e.code()).isEqualTo("FILE_STORAGE_UNAVAILABLE"));
        }
        assertThat(jdbc.queryForList("SELECT status FROM product_media WHERE owner_member_id=?", String.class, seller))
                .containsExactly("UPLOADING", "UPLOADING");

        cleanup.cleanup(50);
        assertThat(jdbc.queryForList("SELECT status FROM product_media WHERE owner_member_id=?", String.class, seller))
                .containsExactly("UPLOADING", "UPLOADING");

        jdbc.update(
                "UPDATE product_media SET updated_at = UTC_TIMESTAMP(6) - INTERVAL 61 MINUTE, created_at = UTC_TIMESTAMP(6) - INTERVAL 61 MINUTE WHERE owner_member_id=?",
                seller);
        cleanup.cleanup(50);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM product_media WHERE owner_member_id=?", Integer.class, seller))
                .isZero();
    }

    // ---- 청소 ----

    @Test
    void cleanupRemovesExpiredTempAndDetachedButNotAttached() throws Exception {
        String old = uploadAs(seller, "IMAGE", "a.png", MediaInspectorTests.png(4, 4));
        String fresh = uploadAs(seller, "IMAGE", "b.png", MediaInspectorTests.png(4, 4));
        String attached = uploadAs(seller, "IMAGE", "c.png", MediaInspectorTests.png(4, 4));
        products.create(seller, json.readTree(body(token(attached), null)));
        jdbc.update(
                "UPDATE product_media SET updated_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR, created_at = UTC_TIMESTAMP(6) - INTERVAL 25 HOUR WHERE public_id IN (?,?)",
                old,
                attached);

        var result = cleanup.cleanup(50);
        assertThat(result.removed()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_media WHERE public_id=?", Integer.class, old))
                .isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> storage.open(ProductMedia.storageKey(old)))
                .isInstanceOf(java.io.IOException.class);
        assertThat(mediaStatus(fresh)).isEqualTo("TEMP");
        assertThat(mediaStatus(attached)).isEqualTo("ATTACHED");
        try (var input = storage.open(ProductMedia.storageKey(attached))) {
            assertThat(input.readAllBytes()).isNotEmpty();
        }
    }

    @Test
    void cleanupRetriesDeletingRowsWhoseFileIsAlreadyGone() throws Exception {
        String id = uploadAs(seller, "IMAGE", "a.png", MediaInspectorTests.png(4, 4));
        // 이전 실행이 파일을 지운 뒤 행 삭제 전에 멈춘 상태.
        jdbc.update("UPDATE product_media SET status='DELETING', delete_attempts=2 WHERE public_id=?", id);
        storage.delete(ProductMedia.storageKey(id));
        cleanup.cleanup(50);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM product_media WHERE public_id=?", Integer.class, id))
                .isZero();
    }
}
