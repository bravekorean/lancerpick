package com.example.lancerpick.review;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.order.dto.CreateOrderRequest;
import com.example.lancerpick.order.service.OrderCreationService;
import com.example.lancerpick.review.dto.ReviewRequest;
import com.example.lancerpick.review.service.ReviewService;
import com.example.lancerpick.support.IntegrationTest;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;

@IntegrationTest
@AutoConfigureMockMvc
class ReviewIntegrationTests {
    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    ReviewService reviews;

    @Autowired
    OrderCreationService creation;

    long buyer, seller, stranger, product, category, order;
    List<Long> orderIds = new ArrayList<>();
    List<Long> extraProducts = new ArrayList<>();

    record Principal(Long memberId) implements AuthenticatedMember {}

    @Autowired
    com.example.lancerpick.common.file.FileStorage storage;

    @Autowired
    com.example.lancerpick.order.media.OrderMediaCleanupService mediaCleanup;

    @Autowired
    com.example.lancerpick.order.service.OrderDeliveryService deliveries;

    @Autowired
    tools.jackson.databind.json.JsonMapper json;

    static final String PHOTO = "/api/order-media/";

    org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder upload(
            long member, String purpose) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(3, 3, 1), "png", bytes);
        var builder =
                purpose.equals("REQUEST") ? multipart("/api/order-media") : multipart("/api/orders/{id}/media", order);
        if (purpose.equals("REQUEST")) builder.param("productId", "" + product);
        builder.file(
                new org.springframework.mock.web.MockMultipartFile("file", "a.png", "image/png", bytes.toByteArray()));
        builder.param("purpose", purpose).with(authentication(auth(member))).with(req -> {
            req.setContent(new byte[500]);
            return req;
        });
        return builder;
    }

    String photo(long member, String purpose) throws Exception {
        var response = mvc.perform(upload(member, purpose).with(csrf().asHeader()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn()
                .getResponse();
        return json.readTree(response.getContentAsString()).get("id").asString();
    }

    @Test
    void reviewPhotoPermissionsAndOrderedList() throws Exception {
        mvc.perform(upload(buyer, "REVIEW").with(csrf().asHeader())).andExpect(status().isConflict());
        complete(order);
        mvc.perform(upload(buyer, "REVIEW").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(upload(seller, "REVIEW").with(csrf().asHeader())).andExpect(status().isForbidden());
        mvc.perform(upload(stranger, "REVIEW").with(csrf().asHeader())).andExpect(status().isNotFound());
        String a = photo(buyer, "REVIEW"), b = photo(buyer, "REVIEW");
        mvc.perform(get(PHOTO + a)).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + a).with(authentication(auth(seller)))).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + a).with(authentication(auth(buyer))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"));
        jdbc.update("UPDATE members SET role='ADMIN' WHERE id=?", stranger);
        mvc.perform(get(PHOTO + a).with(authentication(auth(stranger)))).andExpect(status().isOk());
        mvc.perform(post("/api/orders/{id}/review", order)
                        .with(authentication(auth(buyer)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("rating", 5, "photoIds", List.of(b, a)))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.photoIds[0]").value(b));
        mvc.perform(get(PHOTO + a))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, max-age=300"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"));
        mvc.perform(get("/api/products/{id}/reviews", product))
                .andExpect(jsonPath("$.items[0].photoIds[1]").value(a));
        mvc.perform(get("/api/orders/{id}", order).with(authentication(auth(buyer))))
                .andExpect(jsonPath("$.review.photoIds[0]").value(b));
        mvc.perform(upload(buyer, "REVIEW").with(csrf().asHeader())).andExpect(status().isConflict());
        jdbc.update("UPDATE products SET is_hidden=1 WHERE id=?", product);
        mvc.perform(get(PHOTO + a)).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + a).with(authentication(auth(seller)))).andExpect(status().isOk());
        mvc.perform(delete(PHOTO + a).with(authentication(auth(buyer))).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void invalidSecondPhotoRollsBackFirstAndReview() throws Exception {
        complete(order);
        long other = newOrder();
        String first = photo(buyer, "REVIEW"), second = photo(buyer, "REVIEW");
        for (String change : List.of(
                "order_id=" + other, "purpose='DELIVERY'", "uploader_member_id=" + seller, "status='DELETING'")) {
            jdbc.update(
                    "UPDATE order_media SET order_id=?,purpose='REVIEW',uploader_member_id=?,status='TEMP' WHERE public_id=?",
                    order,
                    buyer,
                    second);
            jdbc.update("UPDATE order_media SET " + change + " WHERE public_id=?", second);
            mvc.perform(post("/api/orders/{id}/review", order)
                            .with(authentication(auth(buyer)))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("rating", 5, "photoIds", List.of(first, second)))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("MEDIA_UNAVAILABLE"));
            assertThat(jdbc.queryForObject("SELECT status FROM order_media WHERE public_id=?", String.class, first))
                    .isEqualTo("TEMP");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviews WHERE order_id=?", Integer.class, order))
                    .isZero();
        }
        mvc.perform(get(PHOTO + second).with(authentication(auth(buyer)))).andExpect(status().isNotFound());
    }

    @Test
    void ownDeletionRestoresQuotaAndExpiredUploadsAreCleaned() throws Exception {
        complete(order);
        String id = photo(buyer, "REVIEW");
        for (int i = 1; i < 10; i++) photo(buyer, "REVIEW");
        mvc.perform(upload(buyer, "REVIEW").with(csrf().asHeader())).andExpect(status().isConflict());
        mvc.perform(delete(PHOTO + id).with(authentication(auth(seller))).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(delete(PHOTO + id).with(authentication(auth(buyer))).with(csrf()))
                .andExpect(status().isNoContent());
        assertThatThrownBy(() -> storage.open("order-media/" + id)).isInstanceOf(java.io.IOException.class);
        String fresh = photo(buyer, "REVIEW");
        jdbc.update(
                "UPDATE order_media SET created_at=created_at-INTERVAL 2 DAY,updated_at=updated_at-INTERVAL 2 DAY WHERE order_id=? AND public_id<>?",
                order,
                fresh);
        assertThat(mediaCleanup.cleanup(50).removed()).isEqualTo(9);
        mvc.perform(get(PHOTO + fresh).with(authentication(auth(buyer)))).andExpect(status().isOk());
    }

    @Test
    void deliveryIsPrivateAndImmutable() throws Exception {
        jdbc.update(
                "UPDATE orders SET status='IN_PROGRESS',accepted_at=created_at,buyer_confirmed_terms_at=created_at,paid_at=created_at,due_at=DATE_ADD(created_at,INTERVAL 3 DAY) WHERE id=?",
                order);
        mvc.perform(upload(buyer, "DELIVERY").with(csrf().asHeader())).andExpect(status().isForbidden());
        String id = photo(seller, "DELIVERY");
        var request =
                new com.example.lancerpick.order.dto.CreateDeliveryRequest("완료", "https://example.org", 1, List.of(id));
        var detail = deliveries.submit(seller, "" + order, request);
        assertThat(detail.deliveries().getFirst().photoIds()).containsExactly(id);
        assertThatThrownBy(() -> deliveries.submit(seller, "" + order, request)).isInstanceOf(BusinessException.class);
        mvc.perform(get(PHOTO + id)).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + id).with(authentication(auth(stranger)))).andExpect(status().isNotFound());
        for (long participant : List.of(buyer, seller))
            mvc.perform(get(PHOTO + id).with(authentication(auth(participant)))).andExpect(status().isOk());
        mvc.perform(upload(seller, "DELIVERY").with(csrf().asHeader())).andExpect(status().isConflict());
    }

    @RepeatedTest(10)
    void concurrentDeleteAndSubmitHaveExactlyOneWinner() throws Exception {
        complete(order);
        String id = photo(buyer, "REVIEW");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var submit = pool.submit(() -> {
                start.await();
                return mvc.perform(post("/api/orders/{id}/review", order)
                                .with(authentication(auth(buyer)))
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("rating", 5, "photoIds", List.of(id)))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            var discard = pool.submit(() -> {
                start.await();
                return mvc.perform(delete(PHOTO + id)
                                .with(authentication(auth(buyer)))
                                .with(csrf()))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            start.countDown();
            int status = submit.get(10, TimeUnit.SECONDS);
            assertThat(status).isIn(201, 409);
            assertThat(discard.get(10, TimeUnit.SECONDS)).isEqualTo(status == 201 ? 404 : 204);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviews WHERE order_id=?", Integer.class, order))
                    .isEqualTo(status == 201 ? 1 : 0);
        }
    }

    @Test
    void reviewRejectsMalformedDuplicateAndExcessPhotos() throws Exception {
        complete(order);
        String id = UUID.randomUUID().toString();
        for (Object input : List.of(
                "bad",
                List.of(1),
                List.of("not-a-uuid"),
                List.of(id, id),
                java.util.stream.IntStream.range(0, 6)
                        .mapToObj(i -> UUID.randomUUID().toString())
                        .toList())) {
            mvc.perform(post("/api/orders/{id}/review", order)
                            .with(authentication(auth(buyer)))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("rating", 5, "photoIds", input))))
                    .andExpect(status().isBadRequest());
        }
    }

    CreateOrderRequest request(String key, List<String> photos) {
        return new CreateOrderRequest("" + product, 0L, "참고 사진", key, photos);
    }

    @Test
    void requestPhotosAttachOnceAndStayPrivate() throws Exception {
        mvc.perform(upload(seller, "REQUEST").with(csrf().asHeader())).andExpect(status().isConflict());
        jdbc.update("UPDATE products SET is_hidden=1 WHERE id=?", product);
        mvc.perform(upload(buyer, "REQUEST").with(csrf().asHeader())).andExpect(status().isNotFound());
        jdbc.update("UPDATE products SET is_hidden=0 WHERE id=?", product);
        String a = photo(buyer, "REQUEST"), b = photo(buyer, "REQUEST");
        mvc.perform(get(PHOTO + a).with(authentication(auth(buyer)))).andExpect(status().isOk());
        mvc.perform(get(PHOTO + a).with(authentication(auth(seller)))).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + a).with(authentication(auth(stranger)))).andExpect(status().isNotFound());
        String key = UUID.randomUUID().toString();
        long created = creation.create(buyer, request(key, List.of(b, a))).orderId();
        orderIds.add(created);
        assertThat(creation.create(buyer, request(key, List.of(a))).orderId()).isEqualTo(created);
        for (long participant : List.of(buyer, seller)) {
            mvc.perform(get(PHOTO + a).with(authentication(auth(participant)))).andExpect(status().isOk());
            mvc.perform(get("/api/orders/" + created).with(authentication(auth(participant))))
                    .andExpect(jsonPath("$.requestPhotoIds[0]").value(b))
                    .andExpect(jsonPath("$.requestPhotoIds[1]").value(a));
        }
        mvc.perform(get(PHOTO + a)).andExpect(status().isNotFound());
        mvc.perform(get(PHOTO + a).with(authentication(auth(stranger)))).andExpect(status().isNotFound());
        jdbc.update("UPDATE members SET role='ADMIN' WHERE id=?", stranger);
        mvc.perform(get(PHOTO + a).with(authentication(auth(stranger)))).andExpect(status().isOk());
        assertThatThrownBy(
                        () -> creation.create(buyer, request(UUID.randomUUID().toString(), List.of(a))))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void unavailableReferenceRollsBackOrderAndAllLinks() throws Exception {
        complete(order);
        String first = photo(buyer, "REQUEST"),
                foreign = photo(stranger, "REQUEST"),
                deleting = photo(buyer, "REQUEST"),
                review = photo(buyer, "REVIEW");
        jdbc.update("UPDATE order_media SET status='DELETING' WHERE public_id=?", deleting);
        assertThatThrownBy(() -> jdbc.update("UPDATE order_media SET order_id=NULL WHERE public_id=?", review))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        for (String invalid : List.of(foreign, deleting, review, first)) {
            String key = UUID.randomUUID().toString();
            assertThatThrownBy(() -> creation.create(buyer, request(key, List.of(first, invalid))))
                    .isInstanceOf(BusinessException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE buyer_id=?", Long.class, buyer))
                    .isEqualTo(1L);
            assertThat(jdbc.queryForObject("SELECT status FROM order_media WHERE public_id=?", String.class, first))
                    .isEqualTo("TEMP");
        }
    }

    @Test
    void requestQuotaDeletionAndExpiry() throws Exception {
        String first = photo(buyer, "REQUEST");
        for (int i = 1; i < 10; i++) photo(buyer, "REQUEST");
        mvc.perform(upload(buyer, "REQUEST").with(csrf().asHeader())).andExpect(status().isConflict());
        mvc.perform(delete(PHOTO + first).with(authentication(auth(buyer))).with(csrf()))
                .andExpect(status().isNoContent());
        String last = photo(buyer, "REQUEST");
        jdbc.update(
                "UPDATE order_media SET created_at=created_at-INTERVAL 2 DAY,updated_at=updated_at-INTERVAL 2 DAY WHERE public_id=?",
                last);
        mediaCleanup.cleanup(50);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_media WHERE public_id=?", Long.class, last))
                .isZero();
    }

    @Test
    void requestPhotoHttpContract() throws Exception {
        mvc.perform(upload(buyer, "REQUEST").with(csrf())).andExpect(status().isForbidden());
        String id = photo(buyer, "REQUEST");
        String key = UUID.randomUUID().toString();
        for (var ids : List.of(List.of(id, id), List.of(1), List.of(id, id, id, id, id, id))) {
            var payload = Map.of(
                    "productId",
                    "" + product,
                    "expectedProductVersion",
                    0,
                    "requestKey",
                    key,
                    "requirements",
                    "참고 사진",
                    "photoIds",
                    ids);
            mvc.perform(post("/api/orders")
                            .with(authentication(auth(buyer)))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(payload)))
                    .andExpect(status().isBadRequest());
        }
        var result = mvc.perform(post("/api/orders")
                        .with(authentication(auth(buyer)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request(key, List.of(id)))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse();
        var body = json.readTree(result.getContentAsString());
        orderIds.add(Long.parseLong(body.get("id").asString()));
        assertThat(body.get("requestPhotoIds").get(0).asString()).isEqualTo(id);
    }

    @BeforeEach
    void setup() {
        buyer = member();
        seller = member();
        stranger = member();
        category = insert(
                "INSERT INTO categories(name,display_order) VALUES (?,0)",
                UUID.randomUUID().toString());
        product = newProduct();
        order = newOrder();
    }

    long newProduct() {
        return insert("""
                INSERT INTO products(seller_id,category_id,title,description,scope_description,preparation_description,
                price,duration_days,created_at,updated_at) VALUES (?,?,'상품','설명','범위','준비',50000,3,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """, seller, category);
    }

    void inProgress(long id) {
        jdbc.update(
                "UPDATE orders SET status='IN_PROGRESS',accepted_at=created_at,buyer_confirmed_terms_at=created_at,paid_at=created_at,due_at=DATE_ADD(created_at,INTERVAL 3 DAY) WHERE id=?",
                id);
    }

    String postOrder(String key, List<String> photos) throws Exception {
        return mvc.perform(post("/api/orders")
                        .with(authentication(auth(buyer)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request(key, photos))))
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    @Test
    void requestPhotoOnlyAttachesToTheProductItWasUploadedFor() throws Exception {
        String own = photo(buyer, "REQUEST");
        long original = product;
        product = newProduct();
        extraProducts.add(product);
        String elsewhere = photo(buyer, "REQUEST");
        product = original;
        var failed = mvc.perform(post("/api/orders")
                        .with(authentication(auth(buyer)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                request(UUID.randomUUID().toString(), List.of(own, elsewhere)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEDIA_UNAVAILABLE"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("photoIds[1]"))
                .andExpect(jsonPath("$.fieldErrors[0].code").value("MEDIA_UNAVAILABLE"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(failed).doesNotContain(elsewhere);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE buyer_id=?", Long.class, buyer))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT status FROM order_media WHERE public_id=?", String.class, own))
                .isEqualTo("TEMP");
        var body = json.readTree(postOrder(UUID.randomUUID().toString(), List.of(own)));
        orderIds.add(Long.parseLong(body.get("id").asString()));
    }

    @Test
    void unlinkedRequestPhotosExpireAfterTwoHoursButOrderPhotosKeepADay() throws Exception {
        String stale = photo(buyer, "REQUEST"), fresh = photo(buyer, "REQUEST");
        complete(order);
        String review = photo(buyer, "REVIEW");
        jdbc.update(
                "UPDATE order_media SET created_at=created_at-INTERVAL 3 HOUR,updated_at=updated_at-INTERVAL 3 HOUR WHERE public_id IN (?,?)",
                stale,
                review);
        jdbc.update(
                "UPDATE order_media SET created_at=created_at-INTERVAL 1 HOUR,updated_at=updated_at-INTERVAL 1 HOUR WHERE public_id=?",
                fresh);
        assertThat(mediaCleanup.cleanup(50).removed()).isEqualTo(1);
        assertThat(jdbc.queryForList(
                        "SELECT public_id FROM order_media WHERE uploader_member_id=?", String.class, buyer))
                .containsExactlyInAnyOrder(fresh, review);
    }

    @Test
    void unavailableDeliveryPhotoRollsBackTheWholeDelivery() throws Exception {
        mvc.perform(upload(seller, "DELIVERY").with(csrf().asHeader())).andExpect(status().isConflict());
        inProgress(order);
        String first = photo(seller, "DELIVERY"), second = photo(seller, "DELIVERY");
        jdbc.update("UPDATE order_media SET status='DELETING' WHERE public_id=?", second);
        mvc.perform(post("/api/orders/{id}/deliveries", order)
                        .with(authentication(auth(seller)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "description",
                                "완료",
                                "resultUrl",
                                "https://example.org",
                                "expectedSequenceNo",
                                1,
                                "photoIds",
                                List.of(first, second)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEDIA_UNAVAILABLE"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("photoIds[1]"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE order_id=?", Integer.class, order))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("IN_PROGRESS");
        assertThat(jdbc.queryForObject("SELECT status FROM order_media WHERE public_id=?", String.class, first))
                .isEqualTo("TEMP");
    }

    @Test
    void databaseRejectsPhotosPointingAtAnotherOrdersRecords() throws Exception {
        inProgress(order);
        String id = photo(seller, "DELIVERY");
        deliveries.submit(
                seller,
                "" + order,
                new com.example.lancerpick.order.dto.CreateDeliveryRequest(
                        "완료", "https://example.org", 1, List.of(id)));
        long other = newOrder();
        var violation = org.springframework.dao.DataAccessException.class;
        // 복합 FK: 사진의 주문과 납품의 주문이 달라지면 거절한다.
        assertThatThrownBy(() -> jdbc.update("UPDATE order_media SET order_id=? WHERE public_id=?", other, id))
                .isInstanceOf(violation);
        String temp = photo(buyer, "REQUEST");
        for (String change : List.of("product_id=NULL", "purpose='DELIVERY'", "purpose='REVIEW'")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE order_media SET " + change + " WHERE public_id=?", temp))
                    .as(change)
                    .isInstanceOf(violation);
        }
        assertThatThrownBy(() -> jdbc.update("UPDATE order_media SET product_id=? WHERE public_id=?", product, id))
                .isInstanceOf(violation);
    }

    long newOrder() {
        long id = creation.create(
                        buyer,
                        new CreateOrderRequest(
                                Long.toString(product),
                                0L,
                                "요구사항",
                                UUID.randomUUID().toString()))
                .orderId();
        orderIds.add(id);
        return id;
    }

    void complete(long id) {
        jdbc.update("""
                UPDATE orders SET status='COMPLETED',accepted_at=created_at,buyer_confirmed_terms_at=created_at,
                paid_at=created_at,due_at=DATE_ADD(created_at,INTERVAL 3 DAY),completed_at=created_at,updated_at=created_at WHERE id=?
                """, id);
    }

    @AfterEach
    void cleanup() throws Exception {
        for (String id : jdbc.queryForList(
                "SELECT public_id FROM order_media WHERE order_id IS NULL AND uploader_member_id IN (?,?,?)",
                String.class,
                buyer,
                seller,
                stranger)) storage.delete("order-media/" + id);
        jdbc.update(
                "DELETE FROM order_media WHERE order_id IS NULL AND uploader_member_id IN (?,?,?)",
                buyer,
                seller,
                stranger);
        for (long id : orderIds) {
            for (String idValue :
                    jdbc.queryForList("SELECT public_id FROM order_media WHERE order_id=?", String.class, id))
                storage.delete("order-media/" + idValue);
            jdbc.update("DELETE FROM order_media WHERE order_id=?", id);
            jdbc.update("DELETE FROM deliveries WHERE order_id=?", id);
            jdbc.update("DELETE FROM reviews WHERE order_id=?", id);
            jdbc.update("DELETE FROM order_histories WHERE order_id=?", id);
            jdbc.update("DELETE FROM order_snapshots WHERE order_id=?", id);
            jdbc.update("DELETE FROM orders WHERE id=?", id);
        }
        for (long id : extraProducts) jdbc.update("DELETE FROM products WHERE id=?", id);
        jdbc.update("DELETE FROM products WHERE id=?", product);
        jdbc.update("DELETE FROM categories WHERE id=?", category);
        for (long id : new long[] {buyer, seller, stranger}) jdbc.update("DELETE FROM members WHERE id=?", id);
    }

    @Test
    void buyerWritesOnceAndOrderDetailNoLongerOffersWrite() throws Exception {
        complete(order);
        mvc.perform(post("/api/orders/{id}/review", order)
                        .with(authentication(auth(buyer)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":5,\"content\":\"　좋아요\\r\\n감사해요　\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.orderId").value(Long.toString(order)))
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.content").value("좋아요\n감사해요"))
                .andExpect(jsonPath("$.createdAt").value(org.hamcrest.Matchers.endsWith("Z")));
        assertThatThrownBy(() -> reviews.write(buyer, "" + order, new ReviewRequest(4, null)))
                .isInstanceOfSatisfying(
                        BusinessException.class, e -> assertThat(e.code()).isEqualTo("REVIEW_ALREADY_EXISTS"));
        mvc.perform(get("/api/orders/{id}", order).with(authentication(auth(buyer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.review.rating").value(5))
                .andExpect(jsonPath("$.allowedActions").isEmpty());
    }

    @Test
    void permissionsAndOrderStatusAreEnforced() throws Exception {
        mvc.perform(post("/api/orders/{id}/review", order)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":5}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/orders/{id}/review", order)
                        .with(authentication(auth(buyer)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":5}"))
                .andExpect(status().isForbidden());
        expectWrite(buyer, "{\"rating\":5}", 409);
        complete(order);
        expectWrite(seller, "{\"rating\":5}", 403);
        expectWrite(stranger, "{\"rating\":5}", 404);
        expectWrite(buyer, "{\"rating\":5,\"content\":null}", 201);
    }

    @Test
    void invalidInputsAndUnicodeLimitsDoNotWrite() throws Exception {
        complete(order);
        for (String body : List.of(
                "{}",
                "{\"rating\":0}",
                "{\"rating\":6}",
                "{\"rating\":1.5}",
                "{\"rating\":\"5\"}",
                "{\"rating\":true}",
                "{\"rating\":5,\"content\":\"　\"}",
                "{\"rating\":5,\"content\":\"" + "😀".repeat(2001) + "\"}")) {
            expectWrite(buyer, body, 400);
        }
        expectWrite(buyer, "{\"rating\":1,\"content\":\"" + "😀".repeat(2000) + "\"}", 201);
    }

    @Test
    void publicListPaginatesDeterministicallyAndNeverExposesOrderOrMemberIds() throws Exception {
        complete(order);
        reviews.write(buyer, "" + order, new ReviewRequest(5, "<script>text</script>"));
        long second = newOrder();
        complete(second);
        var later = reviews.write(buyer, "" + second, new ReviewRequest(1, null));
        jdbc.update("UPDATE reviews SET created_at='2026-11-04 01:00:00' WHERE order_id IN (?,?)", order, second);
        mvc.perform(get("/api/products/{id}/reviews", product).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.summary.reviewCount").value(2))
                .andExpect(jsonPath("$.summary.averageRating").value(3.0))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].id").value(later.id()))
                .andExpect(jsonPath("$.items[0].orderId").doesNotExist())
                .andExpect(jsonPath("$.items[0].authorId").doesNotExist())
                .andExpect(jsonPath("$.items[0].content").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/products/{id}/reviews", product).param("page", "2147483647"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get("/api/products/{id}/reviews", product)
                        .param("rating", "1")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.summary.reviewCount").value(2))
                .andExpect(jsonPath("$.summary.averageRating").value(3.0))
                .andExpect(jsonPath("$.items[0].id").value(later.id()));
        mvc.perform(get("/api/products/{id}/reviews", product).param("rating", "4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.summary.reviewCount").value(2));
        for (String[] param : new String[][] {
            {"page", "-1"},
            {"size", "101"},
            {"size", "0"},
            {"page", "abc"},
            {"rating", "0"},
            {"rating", "6"},
            {"rating", ""},
            {"rating", "1.5"},
            {"rating", "0x5"}
        }) {
            mvc.perform(get("/api/products/{id}/reviews", product).param(param[0], param[1]))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void hiddenOrStoppedPublicListIs404ButBuyerCanStillWriteAndReadOrderReview() throws Exception {
        mvc.perform(get("/api/products/{id}/reviews", product))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.summary.reviewCount").value(0))
                .andExpect(jsonPath("$.summary.averageRating").value(org.hamcrest.Matchers.nullValue()));
        for (String field : List.of("is_hidden=1", "sale_status='STOPPED'")) {
            jdbc.update("UPDATE products SET " + field + " WHERE id=?", product);
            mvc.perform(get("/api/products/{id}/reviews", product)).andExpect(status().isNotFound());
            mvc.perform(get("/api/products/{id}/reviews", product).param("rating", "5"))
                    .andExpect(status().isNotFound());
            jdbc.update("UPDATE products SET is_hidden=0,sale_status='ON_SALE' WHERE id=?", product);
        }
        jdbc.update("UPDATE products SET is_hidden=1,sale_status='STOPPED' WHERE id=?", product);
        complete(order);
        expectWrite(buyer, "{\"rating\":4}", 201);
    }

    @Test
    void simultaneousSubmissionsCreateExactlyOneReview() throws Exception {
        complete(order);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var jobs = new ArrayList<Future<String>>();
            for (int i = 0; i < 3; i++)
                jobs.add(pool.submit(() -> {
                    start.await();
                    try {
                        reviews.write(buyer, "" + order, new ReviewRequest(5, null));
                        return "CREATED";
                    } catch (BusinessException e) {
                        return e.code();
                    }
                }));
            start.countDown();
            var results = new ArrayList<String>();
            for (var job : jobs) results.add(job.get(30, TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder("CREATED", "REVIEW_ALREADY_EXISTS", "REVIEW_ALREADY_EXISTS");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reviews WHERE order_id=?", Long.class, order))
                .isEqualTo(1);
    }

    void expectWrite(long memberId, String body, int status) throws Exception {
        mvc.perform(post("/api/orders/{id}/review", order)
                        .with(authentication(auth(memberId)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is(status));
    }

    UsernamePasswordAuthenticationToken auth(long id) {
        return UsernamePasswordAuthenticationToken.authenticated(new Principal(id), null, List.of());
    }

    long member() {
        return insert(
                "INSERT INTO members(email,password_hash,display_name,role,created_at,updated_at) VALUES (?,'fixture','후기 회원','USER',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))",
                UUID.randomUUID() + "@test.invalid");
    }

    long insert(String sql, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                    for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
                    return statement;
                },
                key);
        return key.getKey().longValue();
    }
}
