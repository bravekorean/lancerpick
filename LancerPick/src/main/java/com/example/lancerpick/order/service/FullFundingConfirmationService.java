package com.example.lancerpick.order.service;

import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.notification.service.OrderEventPublisher;
import com.example.lancerpick.order.dto.OrderDetailResponse;
import com.example.lancerpick.order.entity.CancellationRequestStatus;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderClosure;
import com.example.lancerpick.order.entity.OrderHistory;
import com.example.lancerpick.order.entity.OrderResponseTimer;
import com.example.lancerpick.order.entity.OrderStatus;
import com.example.lancerpick.order.repository.CancellationRequestRepository;
import com.example.lancerpick.order.repository.DeliveryRepository;
import com.example.lancerpick.order.repository.OrderClosureRepository;
import com.example.lancerpick.order.repository.OrderDetailQueries;
import com.example.lancerpick.order.repository.OrderHistoryRepository;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.payment.entity.OrderFunds;
import com.example.lancerpick.payment.entity.OrderFundsStatus;
import com.example.lancerpick.payment.entity.Payment;
import com.example.lancerpick.payment.entity.PaymentStatus;
import com.example.lancerpick.payment.repository.OrderFundsRepository;
import com.example.lancerpick.payment.service.FullFundingPolicy;
import com.example.lancerpick.settlement.entity.Settlement;
import com.example.lancerpick.settlement.repository.SettlementRepository;
import com.example.lancerpick.wallet.entity.Wallet;
import com.example.lancerpick.wallet.entity.WalletEntry;
import com.example.lancerpick.wallet.repository.WalletEntryRepository;
import com.example.lancerpick.wallet.repository.WalletRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V3 주문의 구매 확정 지급(구매자 수동 확정·자동 확정 타이머). 실행 회원 공유 잠금 → 주문 배타 잠금 → 판매자 지갑 잠금 순서를 유지한다.
 * 두 경로는 앞단 검증(역할·보안 잠금·타이머 만료)과 오류 코드가 달라 따로 두고, 지급·종료 기록({@link #payoutAndClose})과
 * 보관금 해제·주문 완료·이력({@link #completeOrder})만 공유한다. 수동 확정은 지급 전에 타이머를 닫고, 자동 확정은 종료 기록 뒤 타이머를 만료한다.
 */
@Service
@Profile("!demo")
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class FullFundingConfirmationService {
    private static final int FEE_RATE_BPS = FullFundingPolicy.FEE_RATE_BPS;

    private final OrderRepository orderRepository;
    private final OrderFundsRepository orderFundsRepository;
    private final WalletRepository walletRepository;
    private final WalletEntryRepository walletEntryRepository;
    private final SettlementRepository settlementRepository;
    private final OrderClosureRepository orderClosureRepository;
    private final CancellationRequestRepository cancellationRequestRepository;
    private final DeliveryRepository deliveryRepository;
    private final ReviewTimers reviewTimers;
    private final FullFundingRecords records;
    private final OrderHistoryRepository orderHistoryRepository;
    private final OrderEventPublisher orderEventPublisher;
    private final OrderDetailQueries orderDetailQueries;
    private final OrderCommandLocks commandLocks;
    private final Clock clock;

    public OrderDetailResponse confirm(long memberId, long orderId) {
        var order = lockOrder(memberId, orderId);
        FullFundingRecords.requireRole(order.getBuyerId() == memberId);
        // 인증 필터를 통과한 뒤 보안 잠금이 커밋된 확정 요청이 판매자 지급까지 가지 않게 회원 잠금 아래에서 다시 본다.
        commandLocks.requireNotSecurityLocked(memberId);
        var payment = records.requirePayment(order);
        var orderFunds = records.requireOrderFunds(order, payment);
        records.requirePaymentEntry(order, payment);
        if (order.getStatus() == OrderStatus.COMPLETED) {
            records.requireCompletedRecords(order, payment, orderFunds);
            return orderResponse(order, memberId);
        }
        if (order.getStatus() != OrderStatus.AWAITING_CONFIRMATION
                || payment.status() != PaymentStatus.PAID
                || orderFunds.getStatus() != OrderFundsStatus.HELD) {
            throw FullFundingRecords.orderStateConflict();
        }
        records.requireNoPendingCancellation(order);
        if (!deliveryRepository.existsByOrderIdAndSequenceNo(orderId, 1)
                || (deliveryRepository.revisions(orderId) > 0
                        && !deliveryRepository.existsByOrderIdAndSequenceNo(orderId, 2))) {
            throw FullFundingRecords.integrityError();
        }
        if (records.hasClosureOrSettlement(orderId)) {
            throw FullFundingRecords.integrityError();
        }
        var wallet = walletRepository
                .findByMemberIdForUpdate(order.getSellerId())
                .orElseThrow(FullFundingRecords::integrityError);
        // 지갑 잠금 대기 중 다른 거래가 지급할 수 있으므로, 잠금 뒤의 시각으로 지급·만료를 함께 판단한다.
        var occurredAt = UtcTimes.nowMicros(clock);
        // 구매자 확정은 활성 자동 확정 타이머를 끝낸다. 만료 시각이 지났으면 자동 확정이 우선이라 충돌로 응답한다.
        reviewTimers.closeForBuyerResponse(order, memberId, occurredAt, ReviewTimers.ORDER_CLOSED);
        payoutAndClose(
                order,
                payment,
                wallet,
                OrderClosure.completed(orderId, memberId, payment.amount(), occurredAt),
                occurredAt);
        completeOrder(order, orderFunds, OrderHistory.completed(orderId, memberId, occurredAt), occurredAt);
        return orderResponse(order, memberId);
    }

    /**
     * 만료된 자동 구매 확정 타이머로 시스템이 구매를 확정한다. 호출자가 주문 배타 잠금과 타이머 만료를 확인한 같은 트랜잭션에서 호출한다. 수동 확정과 같은 금액·원장·정산을
     * 남기고 종료 기록은 SYSTEM/AUTO_CONFIRMED로 구분한다.
     */
    public void autoConfirm(Order order, OrderResponseTimer timer, LocalDateTime occurredAt) {
        if (!order.isFullFunding() || timer.getOrderId() != order.getId() || !timer.isDue(occurredAt)) {
            throw FullFundingRecords.integrityError();
        }
        long orderId = order.getId();
        var payment = records.requirePayment(order);
        var orderFunds = records.requireOrderFunds(order, payment);
        records.requirePaymentEntry(order, payment);
        if (order.getStatus() != OrderStatus.AWAITING_CONFIRMATION
                || payment.status() != PaymentStatus.PAID
                || orderFunds.getStatus() != OrderFundsStatus.HELD
                || !cancellationRequestRepository
                        .findByOrderIdAndStatus(orderId, CancellationRequestStatus.PENDING)
                        .isEmpty()
                || deliveryRepository
                        .findFirstByOrderIdOrderBySequenceNoDesc(orderId)
                        .map(delivery -> delivery.getId() != timer.getDeliveryId())
                        .orElse(true)
                || records.hasClosureOrSettlement(orderId)) {
            throw FullFundingRecords.integrityError();
        }
        var wallet = walletRepository
                .findByMemberIdForUpdate(order.getSellerId())
                .orElseThrow(FullFundingRecords::integrityError);
        // 처리 대상 선정 시각을 지급에 재사용하지 않는다. 다른 주문이 먼저 지갑을 갱신했을 수 있다.
        occurredAt = UtcTimes.nowMicros(clock);
        if (!timer.isDue(occurredAt)) throw FullFundingRecords.integrityError();
        payoutAndClose(
                order,
                payment,
                wallet,
                OrderClosure.autoConfirmed(orderId, timer.getId(), payment.amount(), occurredAt),
                occurredAt);
        timer.expire(occurredAt);
        completeOrder(order, orderFunds, OrderHistory.autoConfirmed(orderId, timer.getId(), occurredAt), occurredAt);
    }

    /** 판매자 지갑 잠금 뒤 호출한다. 판매자 지급·원장·정산을 남기고 종료 기록을 저장한다. */
    private void payoutAndClose(
            Order order, Payment payment, Wallet wallet, OrderClosure closure, LocalDateTime occurredAt) {
        payoutToSeller(order, payment, wallet, occurredAt);
        orderClosureRepository.saveAndFlush(closure);
    }

    /** 보관금을 해제하고 주문을 완료한 뒤 완료 이력을 발행한다. */
    private void completeOrder(Order order, OrderFunds orderFunds, OrderHistory history, LocalDateTime occurredAt) {
        orderFunds.release(occurredAt);
        order.confirm(occurredAt);
        orderRepository.flush();
        orderFundsRepository.flush();
        orderEventPublisher.publish(order, orderHistoryRepository.saveAndFlush(history));
    }

    /** 판매자 지갑 잠금 뒤 호출한다. 수수료를 뺀 금액을 적립하고 원장·정산을 남긴다. */
    private void payoutToSeller(Order order, Payment payment, Wallet wallet, LocalDateTime occurredAt) {
        var distribution = FullFundingPolicy.completed(payment.amount());
        wallet.creditSettlement(distribution.sellerPayout(), occurredAt);
        walletEntryRepository.saveAndFlush(WalletEntry.sellerPayout(
                order.getSellerId(), payment.id(), distribution.sellerPayout(), wallet.getBalance(), occurredAt));
        settlementRepository.saveAndFlush(Settlement.create(order.getId(), payment.amount(), FEE_RATE_BPS, occurredAt));
    }

    // public 진입점이 단독 호출돼도 잠금 순서와 V3·금액 검증을 보장한다. 호출 서비스가 이미 잠갔다면 같은 트랜잭션의 재잠금이다.
    private Order lockOrder(long memberId, long orderId) {
        var order = commandLocks.lockParticipantOrder(memberId, orderId);
        FullFundingRecords.requireFullFunding(order);
        return order;
    }

    private OrderDetailResponse orderResponse(Order order, long memberId) {
        var detail = orderDetailQueries.forParticipant(order.getId(), memberId);
        return OrderAllowedActions.attach(detail, order.getBuyerId() == memberId);
    }
}
