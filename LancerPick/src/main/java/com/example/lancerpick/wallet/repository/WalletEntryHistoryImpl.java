package com.example.lancerpick.wallet.repository;

import com.example.lancerpick.payment.entity.QPayment;
import com.example.lancerpick.wallet.entity.QWalletEntry;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.util.List;

public class WalletEntryHistoryImpl implements WalletEntryHistory {
    private final JPAQueryFactory query;

    public WalletEntryHistoryImpl(EntityManager em) {
        query = new JPAQueryFactory(em);
    }

    @Override
    public List<WalletEntryHistoryRow> findHistory(long memberId, int pageSize, long pageOffset) {
        var e = QWalletEntry.walletEntry;
        var p = QPayment.payment;
        return query
                .select(e, p.orderId)
                .from(e)
                .leftJoin(p)
                .on(p.id.eq(e.paymentId))
                .where(e.memberId.eq(memberId))
                .orderBy(e.createdAt.desc(), e.id.desc())
                .offset(pageOffset)
                .limit(pageSize)
                .fetch()
                .stream()
                .map(tuple -> {
                    var row = tuple.get(e);
                    return new WalletEntryHistoryRow(
                            row.getId(),
                            row.getType(),
                            row.getAmountDelta(),
                            row.getBalanceAfter(),
                            tuple.get(p.orderId),
                            row.getCreatedAt());
                })
                .toList();
    }
}
