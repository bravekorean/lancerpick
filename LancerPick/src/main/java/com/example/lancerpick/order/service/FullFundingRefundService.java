package com.example.lancerpick.order.service;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.notification.service.OrderEventPublisher;
import com.example.lancerpick.order.dto.OrderDetailResponse;
import com.example.lancerpick.order.entity.CancellationRequest;
import com.example.lancerpick.order.entity.CancellationRequestStatus;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderClosure;
import com.example.lancerpick.order.entity.OrderHistory;
import com.example.lancerpick.order.entity.OrderHistoryAction;
import com.example.lancerpick.order.entity.OrderStatus;
import com.example.lancerpick.order.repository.CancellationRequestRepository;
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
import com.example.lancerpick.settlement.repository.SettlementRepository;
import com.example.lancerpick.wallet.entity.Wallet;
import com.example.lancerpick.wallet.entity.WalletEntry;
import com.example.lancerpick.wallet.repository.WalletEntryRepository;
import com.example.lancerpick.wallet.repository.WalletRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V3 주문의 승인 환불(판매자 승인·운영 문의 관리자 승인). 실행 회원 공유 잠금 → 주문 배타 잠금 → 구매자 지갑 잠금 순서를 유지한다.
 * 두 경로는 보관금 반환·원장({@link #refundHeldFunds})과 주문 취소·이력({@link #cancelAndPublish})을 공유한다.
 */
@Service
@Profile("!demo")
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class FullFundingRefundService {
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderFundsRepository orderFundsRepository;
    private final WalletRepository walletRepository;
    private final WalletEntryRepository walletEntryRepository;
    private final SettlementRepository settlementRepository;
    private final OrderClosureRepository orderClosureRepository;
    private final CancellationRequestRepository cancellationRequestRepository;
    private final ReviewTimers reviewTimers;
    private final FullFundingRecords records;
    private final OrderHistoryRepository orderHistoryRepository;
    private final OrderEventPublisher orderEventPublisher;
    private final OrderDetailQueries orderDetailQueries;
    private final OrderCommandLocks commandLocks;
    private final Clock clock;

    public OrderDetailResponse refund(long memberId, long orderId, String reason) {
        var order = lockOrder(memberId, orderId);
        FullFundingRecords.requireRole(order.getSellerId() == memberId);
        var payment = records.requirePayment(order);
        var orderFunds = records.requireOrderFunds(order, payment);
        records.requirePaymentEntry(order, payment);
        if (order.getStatus() == OrderStatus.CANCELLED) {
            var closure = orderClosureRepository.findByOrderId(orderId).orElseThrow(FullFundingRecords::integrityError);
            // 관리자 승인으로 이미 취소된 주문은 판매자 승인의 재전송이 아니다.
            if ("ADMIN_CANCELLATION".equals(closure.getReason())) throw FullFundingRecords.orderStateConflict();
            if (payment.status() != PaymentStatus.REFUNDED
                    || orderFunds.getStatus() != OrderFundsStatus.REFUNDED
                    || !"MUTUAL_CANCELLATION".equals(closure.getReason())
                    || closure.getBuyerRefundAmount() != payment.amount()
                    || settlementRepository.findByOrderId(orderId).isPresent()) {
                throw FullFundingRecords.integrityError();
            }
            records.requireRefundEntry(order, payment);
            return orderResponse(order, memberId);
        }
        if (!order.getStatus().isWorkOpen()
                || payment.status() != PaymentStatus.PAID
                || orderFunds.getStatus() != OrderFundsStatus.HELD) {
            throw FullFundingRecords.orderStateConflict();
        }
        var pendingRequests =
                cancellationRequestRepository.findByOrderIdAndStatus(orderId, CancellationRequestStatus.PENDING);
        if (pendingRequests.size() != 1) {
            throw new BusinessException(ErrorCode.CANCELLATION_REQUEST_REQUIRED, "구매자의 취소 요청을 승인해 주세요.");
        }
        var request = pendingRequests.getFirst();
        if (request.getRequestedBy() != order.getBuyerId()) {
            throw FullFundingRecords.integrityError();
        }
        reviewTimers.requireNoActive(order);
        if (records.hasClosureOrSettlement(orderId)) {
            throw FullFundingRecords.integrityError();
        }
        var wallet = walletRepository
                .findByMemberIdForUpdate(order.getBuyerId())
                .orElseThrow(FullFundingRecords::integrityError);
        var occurredAt = UtcTimes.nowMicros(clock);
        request.approve(memberId, null, occurredAt);
        refundHeldFunds(order, payment, orderFunds, wallet, occurredAt);
        orderClosureRepository.saveAndFlush(
                OrderClosure.refunded(orderId, memberId, request.getId(), payment.amount(), occurredAt));
        cancelAndPublish(order, memberId, occurredAt, null, reason);
        return orderResponse(order, memberId);
    }

    /**
     * 운영 문의(취소 검토)에 대한 관리자 승인 취소(K4). 호출자가 관리자 공유 잠금 → 주문 배타 잠금 → 문의 잠금을 얻고 대기 취소 요청·문의를 확인한 같은
     * 트랜잭션에서 호출한다. 판매자 승인과 같은 전액 반환·원장을 남기고, 취소 요청은 ADMIN 처리로, 종료 기록은 ADMIN_CANCELLATION(문의 ID 포함)으로
     * 구분한다. 처리 시각은 구매자 지갑 잠금 뒤 {@code timeAfterWalletLock}으로 정하고 돌려준다. 호출자는 문의 종료에 같은 시각을 쓴다.
     */
    public LocalDateTime adminRefund(
            Order order,
            CancellationRequest request,
            long adminId,
            long inquiryId,
            String reason,
            Supplier<LocalDateTime> timeAfterWalletLock) {
        long orderId = order.getId();
        if (!order.isFullFunding()
                || request.getOrderId() != orderId
                || request.getRequestedBy() != order.getBuyerId()
                || request.getStatus() != CancellationRequestStatus.PENDING) {
            throw FullFundingRecords.integrityError();
        }
        var payment = records.requirePayment(order);
        var orderFunds = records.requireOrderFunds(order, payment);
        records.requirePaymentEntry(order, payment);
        if (!order.getStatus().isWorkOpen()
                || payment.status() != PaymentStatus.PAID
                || orderFunds.getStatus() != OrderFundsStatus.HELD) {
            throw FullFundingRecords.orderStateConflict();
        }
        // 취소 요청 접수 시 활성 타이머는 이미 끝났다. 남아 있으면 기록 불일치다.
        reviewTimers.requireNoActive(order);
        if (records.hasClosureOrSettlement(orderId)) {
            throw FullFundingRecords.integrityError();
        }
        var wallet = walletRepository
                .findByMemberIdForUpdate(order.getBuyerId())
                .orElseThrow(FullFundingRecords::integrityError);
        // 지갑 잠금 대기 중 같은 구매자의 다른 거래가 지갑을 갱신했을 수 있으므로 잠금 뒤의 시각을 쓴다.
        var occurredAt = timeAfterWalletLock.get();
        request.resolveByAdmin(CancellationRequestStatus.APPROVED, adminId, reason, occurredAt);
        refundHeldFunds(order, payment, orderFunds, wallet, occurredAt);
        orderClosureRepository.saveAndFlush(OrderClosure.adminCancelled(
                orderId, adminId, request.getId(), inquiryId, payment.amount(), occurredAt));
        cancelAndPublish(order, adminId, occurredAt, reason, reason);
        return occurredAt;
    }

    /** 구매자 지갑 잠금 뒤 호출한다. 보관금 전액을 반환하고 원장을 남긴다. */
    private void refundHeldFunds(
            Order order, Payment payment, OrderFunds orderFunds, Wallet wallet, LocalDateTime occurredAt) {
        wallet.refund(payment.amount(), occurredAt);
        payment.refund(occurredAt);
        orderFunds.refund(occurredAt);
        walletEntryRepository.saveAndFlush(WalletEntry.refund(
                order.getBuyerId(), payment.id(), payment.amount(), wallet.getBalance(), occurredAt));
    }

    /** 주문을 취소 상태로 바꾸고 취소 승인·취소 이력을 남긴다. 승인 이력 사유와 취소 사유는 호출 흐름마다 다르다. */
    private void cancelAndPublish(
            Order order, long actorId, LocalDateTime occurredAt, String approvalReason, String cancelReason) {
        var previousStatus = order.getStatus();
        order.cancel(occurredAt);
        orderRepository.flush();
        paymentRepository.flush();
        orderFundsRepository.flush();
        cancellationRequestRepository.flush();
        orderEventPublisher.publish(
                order,
                orderHistoryRepository.saveAndFlush(OrderHistory.cancellationRequestEvent(
                        order.getId(),
                        actorId,
                        OrderHistoryAction.CANCELLATION_APPROVED,
                        previousStatus,
                        occurredAt,
                        approvalReason)));
        orderEventPublisher.publish(
                order,
                orderHistoryRepository.saveAndFlush(
                        OrderHistory.cancelled(order.getId(), actorId, previousStatus, occurredAt, cancelReason)));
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
