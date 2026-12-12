package com.example.lancerpick.member.repository;

import com.example.lancerpick.member.entity.Member;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    interface AuthVersion {
        Long getMemberId();

        Long getVersion();
    }

    @Query("select m.id as memberId, m.authVersion as version from Member m where m.id in :memberIds"
            + " and not exists (select 1 from MemberSanction s where s.memberId=m.id"
            + " and s.kind=com.example.lancerpick.member.entity.SanctionKind.SECURITY_LOCK"
            + " and s.revokedAt is null and s.startsAt<=:now and s.endsAt>:now)")
    List<AuthVersion> findUnlockedAuthVersions(
            @Param("memberIds") Set<Long> memberIds, @Param("now") LocalDateTime now);

    interface PasswordTiming {
        LocalDateTime getPasswordChangedAt();

        LocalDateTime getPasswordRecommendationBaseAt();
    }

    /** Notification integration: timing only, without credentials, email, or a write lock. */
    @Query("select m.passwordChangedAt as passwordChangedAt,"
            + " m.passwordRecommendationBaseAt as passwordRecommendationBaseAt from Member m where m.id=:memberId")
    Optional<PasswordTiming> findPasswordTimingById(@Param("memberId") Long memberId);

    /** 회원가입 시 이메일 중복 확인 */
    boolean existsByEmail(String email);

    /** 로그인 시 이메일로 회원 찾기 */
    Optional<Member> findByEmail(String email);

    /** 관리자 내부 조회에서 현재 DB 권한만 확인한다. */
    @Query("select m.role from Member m where m.id = :memberId")
    Optional<com.example.lancerpick.member.entity.MemberRole> findRoleById(@Param("memberId") Long memberId);

    /**
     * Member 응답의 hasSellerProfile 계산용. 판매자 프로필의 존재 여부만 필요하므로
     * 기존 SellerProfile 매핑에서 개수만 읽는다.
     */
    @Query(value = "select count(s) from SellerProfile s where s.memberId=:memberId")
    Long countSellerProfiles(@Param("memberId") Long memberId);

    /** 세션 폐기 확인용. 회원 엔티티 전체가 아니라 auth_version 한 값만 읽는다(잠금 없음). */
    @Query("select m.authVersion from Member m where m.id = :memberId")
    Optional<Long> findAuthVersionById(@Param("memberId") Long memberId);

    /**
     * 비밀번호 변경용 행 잠금(SELECT ... FOR UPDATE). 같은 회원의 비밀번호 변경이 동시에 들어오면
     * 하나씩 처리되어, 늦게 온 요청은 앞 요청이 올린 auth_version을 보고 거절된다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.id = :memberId")
    Optional<Member> findByIdForUpdate(@Param("memberId") Long memberId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from Member m where m.id = :memberId")
    Optional<Member> findByIdForShare(@Param("memberId") Long memberId);
}
