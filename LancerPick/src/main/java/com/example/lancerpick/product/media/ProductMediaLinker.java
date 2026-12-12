package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상품 등록·수정 트랜잭션 안에서 사진·첨부를 글에 연결한다. 호출자는 이미 회원(등록) 또는 상품(수정) 행 잠금을 잡고 있다.
 *
 * <p>새로 연결할 행은 {@code owner=본인 AND kind 일치 AND status IN (TEMP, DETACHED)} 조건부 UPDATE로 바꾸고 바뀐 행이 1이 아니면
 * 409 {@code MEDIA_UNAVAILABLE}로 트랜잭션 전체를 되돌린다. 이 한 문장이 원자적이라 같은 사진이 두 글에 동시에 붙지 않고, 청소 작업이
 * DELETING으로 확정한 행도 다시 연결되지 않는다. 빠진 행은 DETACHED로 바꾸고 파일은 지우지 않는다(24시간 뒤 청소).
 */
@Component
@RequiredArgsConstructor
public class ProductMediaLinker {
    private final EntityManager em;

    /**
     * @param desired 이 글의 최종 목록(표시 순서). null이면 이 종류는 바꾸지 않는다.
     * @return 연결·순서·분리 중 하나라도 바뀌었으면 true
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean link(long memberId, long productId, ProductMediaKind kind, List<String> desired, LocalDateTime now) {
        if (desired == null) return false;
        var current = new HashSet<>(em.createQuery(
                        "select m.publicId from ProductMedia m where m.productId = :product and m.kind = :kind"
                                + " and m.status = :attached",
                        String.class)
                .setParameter("product", productId)
                .setParameter("kind", kind)
                .setParameter("attached", ProductMediaStatus.ATTACHED)
                .getResultList());
        boolean changed = false;
        for (int order = 0; order < desired.size(); order++) {
            String id = desired.get(order);
            if (current.contains(id)) {
                changed |= em.createQuery("update ProductMedia m set m.displayOrder = :order, m.updatedAt = :now"
                                        + " where m.publicId = :id and m.productId = :product"
                                        + " and m.status = :attached and m.displayOrder <> :order")
                                .setParameter("order", order)
                                .setParameter("now", now)
                                .setParameter("id", id)
                                .setParameter("product", productId)
                                .setParameter("attached", ProductMediaStatus.ATTACHED)
                                .executeUpdate()
                        > 0;
                continue;
            }
            int linked = em.createQuery("update ProductMedia m set m.status = :attached, m.productId = :product,"
                            + " m.displayOrder = :order, m.updatedAt = :now where m.publicId = :id"
                            + " and m.ownerMemberId = :owner and m.kind = :kind and m.status in :linkable")
                    .setParameter("attached", ProductMediaStatus.ATTACHED)
                    .setParameter("product", productId)
                    .setParameter("order", order)
                    .setParameter("now", now)
                    .setParameter("id", id)
                    .setParameter("owner", memberId)
                    .setParameter("kind", kind)
                    .setParameter("linkable", List.of(ProductMediaStatus.TEMP, ProductMediaStatus.DETACHED))
                    .executeUpdate();
            if (linked != 1)
                throw new BusinessException(
                        ErrorCode.MEDIA_UNAVAILABLE,
                        kind == ProductMediaKind.IMAGE
                                ? "본문의 사진 중 사용할 수 없는 사진이 있어요. 사진을 다시 올려 주세요."
                                : "첨부 파일 중 사용할 수 없는 파일이 있어요. 파일을 다시 올려 주세요.");
            changed = true;
        }
        var removed = current.stream().filter(id -> !desired.contains(id)).toList();
        if (!removed.isEmpty()) {
            em.createQuery("update ProductMedia m set m.status = :detached, m.productId = null,"
                            + " m.displayOrder = null, m.updatedAt = :now where m.productId = :product"
                            + " and m.kind = :kind and m.status = :attached and m.publicId in :removed")
                    .setParameter("detached", ProductMediaStatus.DETACHED)
                    .setParameter("now", now)
                    .setParameter("product", productId)
                    .setParameter("kind", kind)
                    .setParameter("attached", ProductMediaStatus.ATTACHED)
                    .setParameter("removed", removed)
                    .executeUpdate();
            changed = true;
        }
        return changed;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<ProductAttachmentResponse> attachments(long productId) {
        return em.createQuery(
                        "select new com.example.lancerpick.product.media.ProductAttachmentResponse("
                                + "m.publicId, m.originalName, m.fileSize, m.contentType) from ProductMedia m"
                                + " where m.productId = :product and m.kind = :kind and m.status = :attached"
                                + " order by m.displayOrder, m.id",
                        ProductAttachmentResponse.class)
                .setParameter("product", productId)
                .setParameter("kind", ProductMediaKind.ATTACHMENT)
                .setParameter("attached", ProductMediaStatus.ATTACHED)
                .getResultList();
    }
}
