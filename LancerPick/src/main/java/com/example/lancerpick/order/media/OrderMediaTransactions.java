package com.example.lancerpick.order.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.entity.MemberRole;
import com.example.lancerpick.member.service.MemberSanctionQuery;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderStatus;
import com.example.lancerpick.product.entity.Product;
import com.example.lancerpick.review.repository.ReviewRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 구매 요청·납품·후기 사진의 짧은 DB 트랜잭션. 저장소 입출력은 이 트랜잭션 밖에서 한다. 상태 변경은 모두 "현재 상태가 맞을 때만" 바꾸는 조건부
 * UPDATE이며 바뀐 행 수로 성공 여부를 판단한다.
 */
@Service
@RequiredArgsConstructor
public class OrderMediaTransactions {
    private final EntityManager em;
    private final Clock clock;
    private final MemberSanctionQuery sanctions;
    private final ReviewRepository reviews;

    /**
     * 업로드 행을 UPLOADING으로 먼저 만든다. 회원 행 배타 잠금 아래에서 구매 요청은 회원별, 납품·후기는 주문·목적별 미제출 한도를 세므로 같은 회원의 동시 업로드가 한도를 넘지 않는다.
     * 주문은 잠그지 않고 읽기만 한다. 상태는 납품·후기 제출 때 주문 잠금 아래에서 다시 확인되므로, 그사이 상태가 바뀌면 제출이 거절되고 사진은
     * TEMP로 남았다가 청소된다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String reserve(
            long memberId, long targetId, OrderMediaPurpose purpose, String contentType, long size, byte[] sha256) {
        if (em.find(Member.class, memberId, LockModeType.PESSIMISTIC_WRITE) == null)
            throw new BusinessException(ErrorCode.AUTHENTICATION_REQUIRED, "로그인이 필요합니다.");
        if (sanctions.restriction(memberId).securityLocked())
            throw new BusinessException(ErrorCode.MEMBER_LOCKED, "보안 잠금 중인 계정입니다.");
        boolean request = purpose == OrderMediaPurpose.REQUEST;
        Long orderId = request ? null : targetId;
        if (request) {
            var product = em.find(Product.class, targetId);
            if (product == null || product.isHidden() || !"ON_SALE".equals(product.getSaleStatus()))
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "상품을 찾을 수 없습니다.");
            if (product.getSellerId().equals(memberId))
                throw new BusinessException(ErrorCode.SELF_PURCHASE_NOT_ALLOWED, "자신의 상품은 주문할 수 없습니다.");
        } else {
            Order order = em.find(Order.class, orderId);
            // 당사자가 아니면 주문 존재 여부를 드러내지 않는다.
            if (order == null
                    || (!order.getBuyerId().equals(memberId)
                            && !order.getSellerId().equals(memberId)))
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "주문을 찾을 수 없습니다.");
            requireUploadable(order, memberId, purpose);
        }
        var pendingQuery = em.createQuery(
                        "select count(m) from OrderMedia m where m.purpose = :purpose"
                                + " and m.uploaderMemberId = :uploader and m.status in :statuses"
                                + (request ? "" : " and m.orderId = :order"),
                        Long.class)
                .setParameter("purpose", purpose)
                .setParameter("uploader", memberId)
                .setParameter("statuses", List.of(OrderMediaStatus.UPLOADING, OrderMediaStatus.TEMP));
        if (!request) pendingQuery.setParameter("order", orderId);
        long pending = pendingQuery.getSingleResult();
        if (pending >= OrderMediaPolicy.maxPending(purpose))
            throw new BusinessException(
                    ErrorCode.MEDIA_QUOTA_EXCEEDED, "아직 제출하지 않은 사진이 너무 많아요. 필요 없는 사진을 지운 뒤 다시 올려 주세요.");
        String publicId = UUID.randomUUID().toString();
        em.persist(OrderMedia.uploading(
                publicId, orderId, request ? targetId : null, memberId, purpose, contentType, size, sha256, now()));
        em.flush();
        return publicId;
    }

    private void requireUploadable(Order order, long memberId, OrderMediaPurpose purpose) {
        OrderStatus status = order.getStatus();
        if (purpose == OrderMediaPurpose.DELIVERY) {
            if (!order.getSellerId().equals(memberId))
                throw new BusinessException(ErrorCode.FORBIDDEN, "판매자만 납품 사진을 올릴 수 있습니다.");
            if (status != OrderStatus.IN_PROGRESS && status != OrderStatus.REVISION_IN_PROGRESS)
                throw new BusinessException(ErrorCode.ORDER_STATE_CONFLICT, "지금은 납품 사진을 올릴 수 없는 상태예요.");
            return;
        }
        if (!order.getBuyerId().equals(memberId))
            throw new BusinessException(ErrorCode.FORBIDDEN, "구매자만 후기 사진을 올릴 수 있습니다.");
        if (status != OrderStatus.COMPLETED)
            throw new BusinessException(ErrorCode.ORDER_STATE_CONFLICT, "구매 확정된 주문에만 후기를 작성할 수 있습니다.");
        if (reviews.existsByOrderId(order.getId()))
            throw new BusinessException(ErrorCode.REVIEW_ALREADY_EXISTS, "이미 작성한 후기가 있습니다.");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean markUploaded(String publicId) {
        return em.createQuery("update OrderMedia m set m.status = :temp, m.updatedAt = :now"
                                + " where m.publicId = :id and m.status = :uploading")
                        .setParameter("temp", OrderMediaStatus.TEMP)
                        .setParameter("now", now())
                        .setParameter("id", publicId)
                        .setParameter("uploading", OrderMediaStatus.UPLOADING)
                        .executeUpdate()
                == 1;
    }

    @Transactional(readOnly = true)
    public Optional<OrderMediaViewRow> findForView(String publicId) {
        return em
                .createQuery(
                        "select new com.example.lancerpick.order.media.OrderMediaViewRow("
                                + "m.publicId, m.orderId, m.uploaderMemberId, m.purpose, m.status, o.buyerId,"
                                + " o.sellerId, p.hidden, p.saleStatus, m.contentType, m.fileSize)"
                                + " from OrderMedia m left join Order o on o.id = m.orderId"
                                + " left join Product p on p.id = o.productId where m.publicId = :id",
                        OrderMediaViewRow.class)
                .setParameter("id", publicId)
                .getResultList()
                .stream()
                .findFirst();
    }

    @Transactional(readOnly = true)
    public boolean isAdmin(long memberId) {
        Member member = em.find(Member.class, memberId);
        return member != null && member.getRole() == MemberRole.ADMIN;
    }

    /**
     * 본인 TEMP 사진 삭제 확정. TEMP → DELETING 조건부 UPDATE라 제출 트랜잭션의 연결 UPDATE(TEMP 조건)와 행 잠금으로 직렬화되어 둘 중 하나만
     * 이긴다. 확정되면 미제출 한도에서 곧바로 빠진다.
     *
     * @return 확정한 행 ID. 본인 TEMP가 아니면 빈 값.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Long> claimOwnTemp(long memberId, String publicId) {
        var ids = em.createQuery(
                        "select m.id from OrderMedia m where m.publicId = :id and m.uploaderMemberId = :uploader"
                                + " and m.status = :temp",
                        Long.class)
                .setParameter("id", publicId)
                .setParameter("uploader", memberId)
                .setParameter("temp", OrderMediaStatus.TEMP)
                .getResultList();
        if (ids.isEmpty()) return Optional.empty();
        int claimed = em.createQuery("update OrderMedia m set m.status = :deleting, m.updatedAt = :now"
                        + " where m.id = :rowId and m.uploaderMemberId = :uploader and m.status = :temp")
                .setParameter("deleting", OrderMediaStatus.DELETING)
                .setParameter("now", now())
                .setParameter("rowId", ids.getFirst())
                .setParameter("uploader", memberId)
                .setParameter("temp", OrderMediaStatus.TEMP)
                .executeUpdate();
        return claimed == 1 ? Optional.of(ids.getFirst()) : Optional.empty();
    }

    // ---- 청소 작업 ----

    /** 이전 실행(또는 본인 삭제)에서 끝나지 않은 DELETING 행. 나이와 관계없이 먼저 처리한다. */
    @Transactional(readOnly = true)
    public List<OrderMediaCleanupRow> deleting(int limit) {
        return em.createQuery(
                        "select new com.example.lancerpick.order.media.OrderMediaCleanupRow("
                                + "m.id, m.publicId, m.deleteAttempts) from OrderMedia m"
                                + " where m.status = :deleting order by m.id",
                        OrderMediaCleanupRow.class)
                .setParameter("deleting", OrderMediaStatus.DELETING)
                .setMaxResults(limit)
                .getResultList();
    }

    /**
     * 기한이 지난 TEMP(구매 요청 2시간, 납품·후기 24시간)와 UPLOADING(1시간) 후보. 확정은 {@link #claimExpired(long)}로 한 행씩 따로
     * 커밋한다. 여러 행을 한 트랜잭션에서 잠그면 여러 장을 연결하는 제출과 행 잠금 순서가 엇갈려 교착할 수 있기 때문이다.
     */
    @Transactional(readOnly = true)
    public List<Long> expiredCandidates(int limit) {
        var cutoffs = new Cutoffs(now());
        return cutoffs.bind(em.createQuery(
                        "select m.id from OrderMedia m where " + Cutoffs.EXPIRED + " order by m.id", Long.class))
                .setMaxResults(limit)
                .getResultList();
    }

    /** 후보 한 행을 같은 기한 조건으로 다시 확인해 DELETING으로 확정한다. 그사이 연결·삭제됐으면 바뀌지 않는다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean claimExpired(long id) {
        var cutoffs = new Cutoffs(now());
        return cutoffs.bind(em.createQuery("update OrderMedia m set m.status = :deleting, m.updatedAt = :now"
                                + " where m.id = :id and " + Cutoffs.EXPIRED))
                        .setParameter("deleting", OrderMediaStatus.DELETING)
                        .setParameter("now", cutoffs.now)
                        .setParameter("id", id)
                        .executeUpdate()
                == 1;
    }

    private record Cutoffs(LocalDateTime now) {
        static final String EXPIRED = "((m.status = :temp and (m.updatedAt < :tempCutoff"
                + " or (m.purpose = :request and m.updatedAt < :requestCutoff)))"
                + " or (m.status = :uploading and m.updatedAt < :uploadingCutoff))";

        <Q extends jakarta.persistence.Query> Q bind(Q query) {
            query.setParameter("temp", OrderMediaStatus.TEMP)
                    .setParameter("tempCutoff", now.minus(OrderMediaPolicy.TEMP_RETENTION))
                    .setParameter("request", OrderMediaPurpose.REQUEST)
                    .setParameter("requestCutoff", now.minus(OrderMediaPolicy.REQUEST_TEMP_RETENTION))
                    .setParameter("uploading", OrderMediaStatus.UPLOADING)
                    .setParameter("uploadingCutoff", now.minus(OrderMediaPolicy.UPLOADING_RETENTION));
            return query;
        }
    }

    /** 저장소 삭제가 끝난 DELETING 행을 지운다. 연결 UPDATE와 같은 public_id 고유 인덱스부터 잠가 PK와의 잠금 순서 역전을 피한다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean remove(String publicId) {
        return em.createQuery("delete from OrderMedia m where m.publicId = :id and m.status = :deleting")
                        .setParameter("id", publicId)
                        .setParameter("deleting", OrderMediaStatus.DELETING)
                        .executeUpdate()
                == 1;
    }

    /** 저장소 삭제 실패. 행은 DELETING으로 남아 다음 청소에서 다시 시도된다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordDeleteFailure(long id) {
        em.createQuery("update OrderMedia m set m.deleteAttempts = m.deleteAttempts + 1,"
                        + " m.lastDeleteErrorAt = :now where m.id = :id and m.status = :deleting")
                .setParameter("now", now())
                .setParameter("id", id)
                .setParameter("deleting", OrderMediaStatus.DELETING)
                .executeUpdate();
    }

    private LocalDateTime now() {
        return UtcTimes.nowMicros(clock);
    }
}
