package com.example.lancerpick.order.service;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.policy.TradePolicyVersion;
import com.example.lancerpick.common.time.UtcTimes;
import com.example.lancerpick.notification.service.OrderEventPublisher;
import com.example.lancerpick.order.dto.CreateOrderRequest;
import com.example.lancerpick.order.entity.Order;
import com.example.lancerpick.order.entity.OrderHistory;
import com.example.lancerpick.order.entity.OrderSnapshot;
import com.example.lancerpick.order.entity.OrderTradeTerms;
import com.example.lancerpick.order.repository.OrderCreationQueries;
import com.example.lancerpick.order.repository.OrderHistoryRepository;
import com.example.lancerpick.order.repository.OrderRepository;
import com.example.lancerpick.order.repository.OrderSnapshotRepository;
import com.example.lancerpick.order.repository.OrderTradeTermsRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Profile("!demo")
public class OrderCreationService {
    private final OrderCreationQueries source;
    private final OrderRepository orders;
    private final OrderSnapshotRepository snapshots;
    private final OrderHistoryRepository histories;
    private final OrderEventPublisher events;
    private final OrderTerms terms;
    private final OrderTradeTermsRepository tradeTerms;
    private final NewOrderPolicy newOrderPolicy;
    private final Clock clock;
    private final NewTradeRestrictions restrictions;

    public OrderCreationService(
            OrderCreationQueries source,
            OrderRepository orders,
            OrderSnapshotRepository snapshots,
            OrderHistoryRepository histories,
            OrderEventPublisher events,
            OrderTerms terms,
            OrderTradeTermsRepository tradeTerms,
            NewOrderPolicy newOrderPolicy,
            Clock clock,
            NewTradeRestrictions restrictions) {
        this.source = source;
        this.orders = orders;
        this.snapshots = snapshots;
        this.histories = histories;
        this.events = events;
        this.terms = terms;
        this.tradeTerms = tradeTerms;
        this.newOrderPolicy = newOrderPolicy;
        this.clock = clock;
        this.restrictions = restrictions;
    }

    /** buyerId는 인증 정보에서만 제공한다. 이 반환값은 HTTP OrderDetail DTO가 아니다. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result create(Long buyerId, CreateOrderRequest request) {
        // 없는 요청 키의 RR 간격 잠금이 서로 다른 구매자의 INSERT를 막지 않도록 한다.
        if (!Integer.valueOf(Isolation.READ_COMMITTED.value())
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new IllegalTransactionStateException("Order creation requires a READ_COMMITTED transaction");
        }
        if (buyerId == null || buyerId <= 0) throw authenticationRequired();
        if (request == null || request.expectedProductVersion() == null || request.expectedProductVersion() < 0) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "주문 입력값을 확인해 주세요.");
        }
        long productId = request.productIdAsLong();
        String key = request.requestKeyAsUuid().toString();
        String requirements = request.normalizedRequirements();

        // 판매자 ID만 사전 조회해 회원 잠금 순서를 정한다. 상품 상태·버전 검사는 기존 키 확인 후다.
        Long sellerIdForLock = source.findProductSellerId(productId).orElse(null);
        if (!source.lockParticipants(buyerId, sellerIdForLock)) throw authenticationRequired();
        var existing = orders.findForCreation(buyerId, key);
        if (existing.isPresent()) {
            Order order = existing.get();
            var snapshot = snapshots
                    .findForCreation(order.getId())
                    .orElseThrow(() -> new BusinessException(
                            HttpStatus.INTERNAL_SERVER_ERROR, "DATA_INTEGRITY_ERROR", "주문 조건 기록을 확인해야 합니다."));
            if (order.getProductId() != productId
                    || !snapshot.getProductVersionSnapshot().equals(request.expectedProductVersion())
                    || !snapshot.getRequirements().equals(requirements)) {
                throw new BusinessException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "다른 주문 입력에 사용된 요청 키입니다.");
            }
            return new Result(order.getId(), false);
        }
        // U7: 같은 요청 키 재전송은 이미 만든 주문을 돌려준다(위). 새 주문만 회원 잠금 뒤 제재를 검사한다.
        restrictions.requireBuyerCanOrder(buyerId);
        if (sellerIdForLock != null) restrictions.requireSellerCanReceiveOrder(sellerIdForLock);

        var product = source.lockProduct(productId).orElseThrow(OrderCreationService::productNotFound);
        if (product.hidden()) throw productNotFound();
        // 사전 조회 후 소유자가 바뀌면 잠그지 않은 회원의 FK를 참조하지 않는다.
        if (sellerIdForLock == null || product.sellerId() != sellerIdForLock) {
            throw new BusinessException(HttpStatus.CONFLICT, "PRODUCT_VERSION_CONFLICT", "변경된 상품 정보를 다시 확인해 주세요.");
        }
        if (!"ON_SALE".equals(product.saleStatus())) {
            throw new BusinessException(HttpStatus.CONFLICT, "PRODUCT_NOT_ORDERABLE", "현재 주문할 수 없는 상품입니다.");
        }
        if (product.sellerId() == buyerId) {
            throw new BusinessException(HttpStatus.CONFLICT, "SELF_PURCHASE_NOT_ALLOWED", "자신의 상품은 주문할 수 없습니다.");
        }
        if (product.version() != request.expectedProductVersion()) {
            throw new BusinessException(HttpStatus.CONFLICT, "PRODUCT_VERSION_CONFLICT", "변경된 상품 정보를 다시 확인해 주세요.");
        }
        // 정책은 생성 시 한 번 고정한다. 기존 주문(같은 요청 키 재전송)은 위에서 이미 반환했다.
        TradePolicyVersion policy = newOrderPolicy.current();
        Long minimumAmount = NewOrderPolicy.minimumAmount(policy);
        if (minimumAmount != null && product.price() < minimumAmount) {
            throw new BusinessException(
                    HttpStatus.CONFLICT, "CONTRACT_MINIMUM_AMOUNT_NOT_MET", "계약 주문은 10,000원 이상인 상품부터 신청할 수 있습니다.");
        }

        LocalDateTime now = UtcTimes.nowMicros(clock);
        Order order = orders.saveAndFlush(Order.create(
                buyerId,
                product.sellerId(),
                product.id(),
                request.requestKeyAsUuid(),
                product.price(),
                product.durationDays(),
                now,
                policy));
        if (policy == TradePolicyVersion.CONTRACT_V3) {
            tradeTerms.saveAndFlush(OrderTradeTerms.fullFunding(order.getId()));
        } else if (policy == TradePolicyVersion.CONTRACT_V2) {
            tradeTerms.saveAndFlush(OrderTradeTerms.contractV2(order.getId()));
        }
        snapshots.saveAndFlush(OrderSnapshot.create(
                order.getId(),
                product.version(),
                product.title(),
                product.description(),
                product.scope(),
                product.preparation(),
                terms.forPolicy(policy),
                requirements));
        events.publish(order, histories.saveAndFlush(OrderHistory.created(order.getId(), buyerId, now)));
        return new Result(order.getId(), true);
    }

    public record Result(Long orderId, boolean created) {}

    private static BusinessException authenticationRequired() {
        return new BusinessException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "로그인이 필요합니다.");
    }

    private static BusinessException productNotFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "상품을 찾을 수 없습니다.");
    }
}
