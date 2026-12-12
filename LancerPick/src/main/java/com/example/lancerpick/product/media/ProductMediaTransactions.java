package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.member.entity.Member;
import com.example.lancerpick.member.entity.MemberRole;
import com.example.lancerpick.member.service.MemberSanctionQuery;
import com.example.lancerpick.seller.entity.SellerProfile;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 업로드·조회·청소의 짧은 DB 트랜잭션. 저장소 입출력(파일 쓰기, S3 호출)은 이 트랜잭션 밖에서 한다. 상태 변경은 모두 "현재 상태가 맞을 때만"
 * 바꾸는 조건부 UPDATE이며, 바뀐 행 수로 성공 여부를 판단한다(useAffectedRows=true).
 */
@Service
@RequiredArgsConstructor
public class ProductMediaTransactions {
    private final EntityManager em;
    private final Clock clock;
    private final MemberSanctionQuery sanctions;

    /**
     * 업로드 행을 UPLOADING으로 먼저 만든다. 회원 행 잠금 아래에서 미연결 업로드 한도를 세므로 같은 회원의 동시 업로드가 한도를 넘지 않는다.
     * 잠금 순서는 상품 등록과 같은 회원 → (상품) → 첨부 행이다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String reserve(
            long memberId, ProductMediaKind kind, String originalName, String contentType, long size, byte[] sha256) {
        if (em.find(Member.class, memberId, LockModeType.PESSIMISTIC_WRITE) == null)
            throw new BusinessException(ErrorCode.AUTHENTICATION_REQUIRED, "로그인이 필요합니다.");
        if (sanctions.restriction(memberId).blocksNewActivity())
            throw new BusinessException(ErrorCode.MEMBER_RESTRICTED, "이용 제한 중에는 파일을 올릴 수 없습니다.");
        if (em.find(SellerProfile.class, memberId) == null)
            throw new BusinessException(ErrorCode.SELLER_PROFILE_REQUIRED, "판매자 프로필을 먼저 등록해 주세요.");
        long pending = em.createQuery(
                        "select count(m) from ProductMedia m where m.ownerMemberId = :owner and m.status in :statuses",
                        Long.class)
                .setParameter("owner", memberId)
                .setParameter("statuses", List.of(ProductMediaStatus.UPLOADING, ProductMediaStatus.TEMP))
                .getSingleResult();
        if (pending >= ProductMediaPolicy.MAX_PENDING_PER_MEMBER)
            throw new BusinessException(
                    ErrorCode.MEDIA_QUOTA_EXCEEDED, "아직 글에 넣지 않은 파일이 너무 많아요. 글을 저장하거나 잠시 후 다시 시도해 주세요.");
        String publicId = UUID.randomUUID().toString();
        em.persist(ProductMedia.uploading(publicId, memberId, kind, originalName, contentType, size, sha256, now()));
        em.flush();
        return publicId;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean markUploaded(String publicId) {
        return em.createQuery("update ProductMedia m set m.status = :temp, m.updatedAt = :now"
                                + " where m.publicId = :id and m.status = :uploading")
                        .setParameter("temp", ProductMediaStatus.TEMP)
                        .setParameter("now", now())
                        .setParameter("id", publicId)
                        .setParameter("uploading", ProductMediaStatus.UPLOADING)
                        .executeUpdate()
                == 1;
    }

    /** 저장소 업로드가 확실히 실패했을 때. 청소 작업이 남은 객체(있다면)와 행을 지운다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean markUploadFailed(String publicId) {
        return em.createQuery("update ProductMedia m set m.status = :deleting, m.updatedAt = :now"
                                + " where m.publicId = :id and m.status = :uploading")
                        .setParameter("deleting", ProductMediaStatus.DELETING)
                        .setParameter("now", now())
                        .setParameter("id", publicId)
                        .setParameter("uploading", ProductMediaStatus.UPLOADING)
                        .executeUpdate()
                == 1;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<MediaViewRow> findForView(String publicId) {
        var rows = em.createQuery(
                        "select new com.example.lancerpick.product.media.MediaViewRow("
                                + "m.publicId, m.ownerMemberId, m.kind, m.status, m.productId, p.sellerId, p.hidden,"
                                + " p.saleStatus, m.originalName, m.contentType, m.fileSize)"
                                + " from ProductMedia m left join Product p on p.id = m.productId"
                                + " where m.publicId = :id",
                        MediaViewRow.class)
                .setParameter("id", publicId)
                .getResultList();
        return rows.stream().findFirst();
    }

    @Transactional(readOnly = true)
    public boolean isAdmin(long memberId) {
        Member member = em.find(Member.class, memberId);
        return member != null && member.getRole() == MemberRole.ADMIN;
    }

    // ---- 청소 작업 ----

    /** 이전 실행에서 끝나지 않은 DELETING 행. 나이와 관계없이 먼저 처리한다. */
    @Transactional(readOnly = true)
    public List<MediaCleanupRow> deleting(int limit) {
        return em.createQuery(
                        "select new com.example.lancerpick.product.media.MediaCleanupRow("
                                + "m.id, m.publicId, m.deleteAttempts) from ProductMedia m"
                                + " where m.status = :deleting order by m.id",
                        MediaCleanupRow.class)
                .setParameter("deleting", ProductMediaStatus.DELETING)
                .setMaxResults(limit)
                .getResultList();
    }

    /**
     * 기한이 지난 TEMP·DETACHED(24시간)와 UPLOADING(1시간)을 DELETING으로 확정한다. 후보를 고른 뒤 행마다 같은 조건을 다시 건 조건부
     * UPDATE로 바꾸므로, 그사이 글에 연결된 행은 확정되지 않는다. DELETING이 된 행은 연결 조건(TEMP·DETACHED)에 걸리지 않아 다시 연결될 수 없다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int claimExpired(int limit) {
        LocalDateTime now = now();
        LocalDateTime tempCutoff = now.minus(ProductMediaPolicy.TEMP_RETENTION);
        LocalDateTime uploadingCutoff = now.minus(ProductMediaPolicy.UPLOADING_RETENTION);
        var candidates = em.createQuery(
                        "select m.id from ProductMedia m where (m.status in :idle and m.updatedAt < :tempCutoff)"
                                + " or (m.status = :uploading and m.updatedAt < :uploadingCutoff) order by m.id",
                        Long.class)
                .setParameter("idle", List.of(ProductMediaStatus.TEMP, ProductMediaStatus.DETACHED))
                .setParameter("tempCutoff", tempCutoff)
                .setParameter("uploading", ProductMediaStatus.UPLOADING)
                .setParameter("uploadingCutoff", uploadingCutoff)
                .setMaxResults(limit)
                .getResultList();
        int claimed = 0;
        for (Long id : candidates) {
            claimed += em.createQuery("update ProductMedia m set m.status = :deleting, m.updatedAt = :now"
                            + " where m.id = :id and ((m.status in :idle and m.updatedAt < :tempCutoff)"
                            + " or (m.status = :uploading and m.updatedAt < :uploadingCutoff))")
                    .setParameter("deleting", ProductMediaStatus.DELETING)
                    .setParameter("now", now)
                    .setParameter("id", id)
                    .setParameter("idle", List.of(ProductMediaStatus.TEMP, ProductMediaStatus.DETACHED))
                    .setParameter("tempCutoff", tempCutoff)
                    .setParameter("uploading", ProductMediaStatus.UPLOADING)
                    .setParameter("uploadingCutoff", uploadingCutoff)
                    .executeUpdate();
        }
        return claimed;
    }

    /** 저장소 삭제가 끝난 DELETING 행을 지운다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean remove(long id) {
        return em.createQuery("delete from ProductMedia m where m.id = :id and m.status = :deleting")
                        .setParameter("id", id)
                        .setParameter("deleting", ProductMediaStatus.DELETING)
                        .executeUpdate()
                == 1;
    }

    /** 저장소 삭제 실패. 행은 DELETING으로 남아 다음 실행에서 다시 시도된다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordDeleteFailure(long id) {
        em.createQuery("update ProductMedia m set m.deleteAttempts = m.deleteAttempts + 1,"
                        + " m.lastDeleteErrorAt = :now where m.id = :id and m.status = :deleting")
                .setParameter("now", now())
                .setParameter("id", id)
                .setParameter("deleting", ProductMediaStatus.DELETING)
                .executeUpdate();
    }

    private LocalDateTime now() {
        return UtcTimes.nowMicros(clock);
    }
}
