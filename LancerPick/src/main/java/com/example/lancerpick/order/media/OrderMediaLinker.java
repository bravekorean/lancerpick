package com.example.lancerpick.order.media;

import com.example.lancerpick.common.exception.ApiError;
import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 생성·납품·후기 제출 트랜잭션 안에서 사진을 연결하고 화면 응답용 사진 목록을 일괄 조회한다.
 * 구매 요청은 주문 생성 직후 order_id가 없고 같은 상품으로 올린 구매자 본인의 TEMP에만 주문 번호를 부여한다.
 *
 * <p>납품·후기 연결은 사진마다 {@code order_id·purpose·uploader 일치 AND status=TEMP} 조건부 UPDATE이며, 바뀐 행이 1이 아니면 409
 * {@code MEDIA_UNAVAILABLE}로 납품·후기 저장까지 전부 되돌린다. 한 문장이 원자적이라 본인 삭제·청소의 DELETING 확정과 경쟁해도 하나만 이긴다.
 * DB 복합 FK가 납품·후기와 사진의 주문 ID 일치를 한 번 더 강제한다.
 */
@Component
@RequiredArgsConstructor
public class OrderMediaLinker {
    private final EntityManager em;

    @Transactional(propagation = Propagation.MANDATORY)
    public void linkDelivery(long orderId, long uploaderId, long deliveryId, List<String> photoIds, LocalDateTime now) {
        link(orderId, uploaderId, OrderMediaPurpose.DELIVERY, "deliveryId", deliveryId, photoIds, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void linkReview(long orderId, long uploaderId, long reviewId, List<String> photoIds, LocalDateTime now) {
        link(orderId, uploaderId, OrderMediaPurpose.REVIEW, "reviewId", reviewId, photoIds, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void linkRequest(long orderId, long buyerId, long productId, List<String> photoIds, LocalDateTime now) {
        for (int i = 0; i < photoIds.size(); i++) {
            int linked = em.createQuery("""
                            update OrderMedia m set m.orderId = :orderId, m.status = :attached,
                                m.displayOrder = :position, m.updatedAt = :now
                            where m.publicId = :id and m.uploaderMemberId = :buyer and m.purpose = :purpose
                                and m.productId = :product and m.status = :temp and m.orderId is null
                            """)
                    .setParameter("orderId", orderId)
                    .setParameter("attached", OrderMediaStatus.ATTACHED)
                    .setParameter("position", i)
                    .setParameter("now", now)
                    .setParameter("id", photoIds.get(i))
                    .setParameter("buyer", buyerId)
                    .setParameter("product", productId)
                    .setParameter("purpose", OrderMediaPurpose.REQUEST)
                    .setParameter("temp", OrderMediaStatus.TEMP)
                    .executeUpdate();
            if (linked != 1) throw unavailable(i);
        }
    }

    @Transactional(readOnly = true)
    public List<String> requestPhotos(long orderId) {
        return em.createQuery(
                        "select m.publicId from OrderMedia m where m.orderId=:orderId and m.purpose=:purpose and m.status=:attached order by m.displayOrder",
                        String.class)
                .setParameter("orderId", orderId)
                .setParameter("purpose", OrderMediaPurpose.REQUEST)
                .setParameter("attached", OrderMediaStatus.ATTACHED)
                .getResultList();
    }

    private void link(
            long orderId,
            long uploaderId,
            OrderMediaPurpose purpose,
            String targetField,
            long targetId,
            List<String> photoIds,
            LocalDateTime now) {
        for (int order = 0; order < photoIds.size(); order++) {
            int linked = em.createQuery("update OrderMedia m set m.status = :attached, m." + targetField + " = :target,"
                            + " m.displayOrder = :order, m.updatedAt = :now where m.publicId = :id"
                            + " and m.orderId = :orderId and m.purpose = :purpose"
                            + " and m.uploaderMemberId = :uploader and m.status = :temp")
                    .setParameter("attached", OrderMediaStatus.ATTACHED)
                    .setParameter("target", targetId)
                    .setParameter("order", order)
                    .setParameter("now", now)
                    .setParameter("id", photoIds.get(order))
                    .setParameter("orderId", orderId)
                    .setParameter("purpose", purpose)
                    .setParameter("uploader", uploaderId)
                    .setParameter("temp", OrderMediaStatus.TEMP)
                    .executeUpdate();
            if (linked != 1) throw unavailable(order);
        }
    }

    /** 몇 번째 사진(photoIds 순서, 0부터)이 연결되지 않았는지 fieldErrors로 알려 화면이 그 사진만 다시 올리게 한다. */
    private static BusinessException unavailable(int index) {
        return new BusinessException(
                ErrorCode.MEDIA_UNAVAILABLE,
                "사용할 수 없는 사진이 있어요. 표시된 사진을 지우거나 다시 올려 주세요.",
                List.of(new ApiError.FieldError("photoIds[" + index + "]", "MEDIA_UNAVAILABLE", "사용할 수 없는 사진이에요.")));
    }

    /** 납품 ID별 사진 ID(표시 순서). 쿼리 1번. */
    @Transactional(readOnly = true)
    public Map<Long, List<String>> deliveryPhotos(Collection<Long> deliveryIds) {
        return photos("deliveryId", deliveryIds);
    }

    /** 후기 ID별 사진 ID(표시 순서). 후기 목록 한 페이지당 쿼리 1번(N+1 없음). */
    @Transactional(readOnly = true)
    public Map<Long, List<String>> reviewPhotos(Collection<Long> reviewIds) {
        return photos("reviewId", reviewIds);
    }

    private Map<Long, List<String>> photos(String targetField, Collection<Long> targetIds) {
        var result = new LinkedHashMap<Long, List<String>>();
        if (targetIds.isEmpty()) return result;
        var rows = em.createQuery(
                        "select m." + targetField + " as target, m.publicId as id from OrderMedia m where m."
                                + targetField + " in :targets and m.status = :attached order by m." + targetField
                                + ", m.displayOrder",
                        Tuple.class)
                .setParameter("targets", targetIds)
                .setParameter("attached", OrderMediaStatus.ATTACHED)
                .getResultList();
        for (Tuple row : rows) {
            result.computeIfAbsent(row.get("target", Long.class), key -> new java.util.ArrayList<>())
                    .add(row.get("id", String.class));
        }
        return result;
    }
}
