package com.example.lancerpick.chat.realtime;

import com.example.lancerpick.common.realtime.LiveChange;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@Profile("!demo")
@RequiredArgsConstructor
public class LiveUpdateDelivery {
    static final String DESTINATION = "/queue/live-updates";
    private static final int MAX_MEMBERS = 512;
    private static final int MAX_ORDERS = 16;

    private final ChatSocketSessions sessions;
    private final SimpMessagingTemplate messaging;
    private final Map<Long, Pending> pending = new HashMap<>();

    @TransactionalEventListener
    public void orderCommitted(LiveChange.OrderChanged change) {
        String orderId = Long.toString(change.orderId());
        committed(new LiveChange(change.buyerId(), orderId, false));
        committed(new LiveChange(change.sellerId(), orderId, false));
    }

    @TransactionalEventListener
    public synchronized void committed(LiveChange change) {
        if (!pending.containsKey(change.memberId()) && pending.size() >= MAX_MEMBERS) return;
        var update = pending.computeIfAbsent(change.memberId(), ignored -> new Pending());
        update.notifications |= change.notifications();
        if (change.orderId() == null || update.allOrders) return;
        update.orderIds.add(change.orderId());
        if (update.orderIds.size() > MAX_ORDERS) {
            update.orderIds.clear();
            update.allOrders = true;
        }
    }

    @EventListener
    synchronized void authorizationRestored(ChatSocketSessions.AuthorizationRestored event) {
        for (var memberId : event.memberIds()) {
            if (!pending.containsKey(memberId) && pending.size() >= MAX_MEMBERS) return;
            pending.computeIfAbsent(memberId, ignored -> new Pending()).authorizationRestored = true;
        }
    }

    @Scheduled(fixedDelay = 200, scheduler = "liveUpdateScheduler")
    void flush() {
        Map<Long, Pending> batch;
        synchronized (this) {
            if (pending.isEmpty()) return;
            batch = Map.copyOf(pending);
            pending.clear();
        }
        sessions.forSubscribers(batch.keySet(), "/user" + DESTINATION, identity -> {
            var update = batch.get(identity.memberId());
            try {
                messaging.convertAndSendToUser(
                        identity.getName(),
                        DESTINATION,
                        new Update(
                                List.copyOf(update.orderIds),
                                update.allOrders,
                                update.notifications,
                                update.authorizationRestored));
            } catch (RuntimeException unavailable) {
                // 신호만 버린다. 저장된 상태는 연결 복구와 주기 재확인으로 읽는다.
            }
        });
    }

    private static class Pending {
        private final Set<String> orderIds = new LinkedHashSet<>();
        private boolean allOrders;
        private boolean notifications;
        private boolean authorizationRestored;
    }

    public record Update(
            List<String> orderIds, boolean allOrders, boolean notifications, boolean authorizationRestored) {}
}
