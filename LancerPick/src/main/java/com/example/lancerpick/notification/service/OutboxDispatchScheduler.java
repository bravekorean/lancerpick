package com.example.lancerpick.notification.service;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 아웃박스를 주기적으로 처리한다. 통합 테스트처럼 DB 정리를 직접 하는 환경에서는
 * lancerpick.notifications.dispatch-enabled=false로 끄고 OutboxDispatcher를 직접 호출한다.
 */
@Configuration
@EnableScheduling
@Profile("!demo")
@ConditionalOnProperty(name = "lancerpick.notifications.dispatch-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxDispatchScheduler {
    private final OutboxDispatcher dispatcher;
    private final ThreadPoolTaskScheduler scheduler;
    private static final int MAX_PENDING = 32;
    private final Set<Long> pending = new LinkedHashSet<>();

    OutboxDispatchScheduler(
            OutboxDispatcher dispatcher, @Qualifier("outboxDispatchExecutor") ThreadPoolTaskScheduler scheduler) {
        this.dispatcher = dispatcher;
        this.scheduler = scheduler;
    }

    @Bean
    static ThreadPoolTaskScheduler outboxDispatchExecutor() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("notification-outbox-");
        return scheduler;
    }

    @TransactionalEventListener
    synchronized void ready(OutboxReady event) {
        if (pending.size() >= MAX_PENDING) return;
        boolean needsScheduling = pending.isEmpty();
        pending.add(event.eventId());
        if (!needsScheduling) return;
        try {
            scheduler.schedule(this::dispatchCommitted, Instant.now().plusMillis(100));
        } catch (org.springframework.core.task.TaskRejectedException stopping) {
            pending.clear();
        }
    }

    private void dispatchCommitted() {
        List<Long> batch;
        synchronized (this) {
            batch = List.copyOf(pending);
            pending.clear();
        }
        for (long id : batch) dispatcher.dispatch(id);
    }

    @Scheduled(
            scheduler = "outboxDispatchExecutor",
            initialDelayString = "${lancerpick.notifications.dispatch-delay-ms:2000}",
            fixedDelayString = "${lancerpick.notifications.dispatch-delay-ms:2000}")
    void dispatch() {
        dispatcher.dispatchDue(100);
    }
}
