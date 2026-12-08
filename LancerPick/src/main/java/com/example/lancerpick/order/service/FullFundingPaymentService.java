package com.example.lancerpick.order.service;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.notification.service.OrderEventPublisher;
import com.example.lancerpick.order.dto.OrderDetailResponse;
import com.example.lancerpick.order.dto.OrderFundsResponse;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderHistory;
import com.example.lancerpick.order.entity.OrderStatus;
import com.example.lancerpick.order.repository.OrderClosureRepository;
import com.example.lancerpick.order.repository.OrderDetailQueries;
import com.example.lancerpick.order.repository.OrderHistoryRepository;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.payment.entity.OrderFunds;
import com.example.lancerpick.payment.entity.OrderFundsStatus;
import com.example.lancerpick.payment.entity.Payment;
import com.example.lancerpick.payment.entity.PaymentStatus;
import com.example.lancerpick.payment.repository.OrderFundsRepository;
import com.example.lancerpick.payment.repository.PaymentRepository;
import com.example.lancerpick.wallet.entity.WalletEntry;
import com.example.lancerpick.wallet.repository.WalletEntryRepository;
import com.example.lancerpick.wallet.repository.WalletRepository;
import java.time.Clock;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V3 주문의 결제 금액 보관(결제)과 보관금 조회. 실행 회원 공유 잠금 → 주문 배타 잠금 → 구매자 지갑 잠금 순서를 유지하며 외부 통신을
 * 포함하지 않는다. 계약·결제·보관금·원장·종료 기록 대사는 {@link FullFundingRecords}가 이 트랜잭션 안에서 맡는다.
 */
@Service
@Profile("!demo")
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class FullFundingPaymentService {
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderFundsRepository orderFundsRepository;
    private final WalletRepository walletRepository;
    private final WalletEntryRepository walletEntryRepository;
    private final OrderClosureRepository orderClosureRepository;
    private final ReviewTimers reviewTimers;
    private final FullFundingRecords records;
    private final OrderHistoryRepository orderHistoryRepository;
    private final OrderEventPublisher orderEventPublisher;
    private final OrderDetailQueries orderDetailQueries;
    private final DeadlineNotices deadlineNotices;
    private final OrderCommandLocks commandLocks;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrderFundsResponse summary(long memberId, long orderId) {
        var order = orderRepository
                .findById(orderId)
                .filter(candidate -> (candidate.getBuyerId() == memberId || candidate.getSellerId() == memberId)
                        && candidate.isFullFunding())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "주문을 찾을 수 없습니다."));
        var existingPayment = records.findValidatedPayment(order);
        if (existingPayment.isEmpty()) {
            return new OrderFundsResponse("NOT_PAID", order.getPriceAmount(), 0, 0, null, null, null, null);
        }
        var payment = existingPayment.get();
        var orderFunds = records.requireOrderFunds(order, payment);
        var closure = orderClosureRepository.findByOrderId(orderId).orElse(null);
        if ((orderFunds.getStatus() == OrderFundsStatus.HELD) != (closure == null)) {
            throw FullFundingRecords.integrityError();
        }
        return new OrderFundsResponse(
                orderFunds.getStatus().name(),
                orderFunds.getAmount(),
                orderFunds.getRemainingAmount(),
                payment.getRefundedAmount(),
                closure == null ? null : closure.getFeeAmount(),
                closure == null ? null : closure.getSellerNetAmount(),
                payment.getPaidAt().atOffset(ZoneOffset.UTC),
                orderFunds.getResolvedAt() == null
                        ? null
                        : orderFunds.getResolvedAt().atOffset(ZoneOffset.UTC));
    }

    public OrderDetailResponse pay(long memberId, long orderId) {
        return payLocked(memberId, lockOrder(memberId, orderId));
    }

    /**
     * OrderPaymentService가 같은 트랜잭션에서 회원 공유 잠금 → 주문 배타 잠금을 얻은 경로.
     * 잠긴 엔티티를 재사용해 동일 회원·주문을 다시 SELECT FOR SHARE/UPDATE 하지 않는다.
     * 외부 진입점 pay(memberId, orderId)는 계속 스스로 잠금을 획득한다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    OrderDetailResponse payLocked(long memberId, Order order) {
        FullFundingRecords.requireFullFunding(order);
        long orderId = order.getId();
        FullFundingRecords.requireRole(order.getBuyerId() == memberId);
        var existingPayment = records.findValidatedPayment(order);
        if (existingPayment.isPresent()) {
            var payment = existingPayment.get();
            var orderFunds = records.requireOrderFunds(order, payment);
            records.requirePaymentEntry(order, payment);
            if (payment.status() == PaymentStatus.REFUNDED) {
                throw new BusinessException(ErrorCode.PAYMENT_ALREADY_REFUNDED, "이미 반환된 결제입니다.");
            }
            if (!(order.getStatus().isWorkOpen() || order.getStatus() == OrderStatus.COMPLETED)) {
                throw FullFundingRecords.integrityError();
            }
            if (order.getStatus() == OrderStatus.COMPLETED) {
                records.requireCompletedRecords(order, payment, orderFunds);
            } else if (orderFunds.getStatus() != OrderFundsStatus.HELD || records.hasClosureOrSettlement(orderId)) {
                throw FullFundingRecords.integrityError();
            }
            return orderResponse(order, memberId);
        }
        if (order.getStatus() != OrderStatus.AWAITING_PAYMENT
                || order.getPaidAt() != null
                || orderFundsRepository.existsById(orderId)
                || records.hasClosureOrSettlement(orderId)) {
            throw FullFundingRecords.orderStateConflict();
        }
        records.requireSignedContract(order);
        records.requireNoPendingCancellation(order);
        reviewTimers.requireNoActive(order);
        var wallet = walletRepository.findByMemberIdForUpdate(memberId).orElseThrow(FullFundingRecords::integrityError);
        var occurredAt = UtcTimes.nowMicros(clock);
        order.pay(occurredAt);
        wallet.debit(order.getPriceAmount(), occurredAt);
        var payment = paymentRepository.saveAndFlush(Payment.fullFunding(orderId, order.getPriceAmount(), occurredAt));
        orderFundsRepository.saveAndFlush(OrderFunds.hold(orderId, payment.id(), payment.amount(), occurredAt));
        walletEntryRepository.saveAndFlush(
                WalletEntry.payment(memberId, payment.id(), payment.amount(), wallet.getBalance(), occurredAt));
        orderEventPublisher.publish(
                order, orderHistoryRepository.saveAndFlush(OrderHistory.paid(orderId, memberId, occurredAt)));
        deadlineNotices.deliveryDue(order, payment.id());
        return orderResponse(order, memberId);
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
