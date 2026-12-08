package com.example.lancerpick.wallet.repository;

import com.example.lancerpick.wallet.entity.QWalletTopup;
import com.example.lancerpick.wallet.entity.WalletTopupStatus;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("!demo")
@ConditionalOnProperty(name = "lancerpick.wallet.topup-recovery.enabled", havingValue = "true")
@Transactional(readOnly = true)
public class TopupRecoveryQueries {
    private final JPAQueryFactory query;
    private static final QWalletTopup topup = QWalletTopup.walletTopup;

    public TopupRecoveryQueries(EntityManager entityManager) {
        query = new JPAQueryFactory(entityManager);
    }

    public long highestId() {
        Long highest = query.select(topup.id.max()).from(topup).fetchOne();
        return highest == null ? 0 : highest;
    }

    public Optional<Long> nextId(long afterId, long highestId, Instant now, Instant staleBefore, int maxAttempts) {
        // ORDER BY id LIMIT 1로 쓰면 MySQL 8.4가 정렬을 피하려고 PK 범위를 처음부터 훑는다.
        // 충전 100만 건 중 후보가 없으면 매 실행마다 100만 행을 읽었다(docs/change-history.md#bulk-topup-1m).
        // MIN(id)는 같은 행을 고르면서 정렬이 없어 status로 시작하는 인덱스의 범위 조회를 쓸 수 있다.
        // 어떤 인덱스를 고를지는 통계·설정에 따라 다르다(측정 환경별 계획은 위 문서 참고).
        return Optional.ofNullable(query.select(topup.id.min())
                .from(topup)
                .where(
                        topup.id.gt(afterId),
                        topup.id.loe(highestId),
                        topup.status.in(WalletTopupStatus.PROCESSING, WalletTopupStatus.UNKNOWN),
                        topup.paymentKey.isNotNull(),
                        topup.processingStartedAt.loe(staleBefore),
                        topup.recoveryAttemptCount.lt(maxAttempts),
                        topup.nextRecoveryAt.isNull().or(topup.nextRecoveryAt.loe(now)),
                        topup.recoveryLeaseUntil.isNull().or(topup.recoveryLeaseUntil.loe(now)))
                .fetchOne());
    }
}
