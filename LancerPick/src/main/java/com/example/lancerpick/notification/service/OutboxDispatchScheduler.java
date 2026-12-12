package com.example.lancerpick.notification.service;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private final AtomicBoolean scheduled = new AtomicBoolean();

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
    void ready(OutboxReady event) {
        if (!scheduled.compareAndSet(false, true)) return;
        try {
            scheduler.schedule(
                    () -> {
                        scheduled.set(false);
                        dispatch();
                    },
                    Instant.now().plusMillis(100));
        } catch (org.springframework.core.task.TaskRejectedException stopping) {
            scheduled.set(false);
        }
    }

    @Scheduled(
            scheduler = "outboxDispatchExecutor",
            initialDelayString = "${lancerpick.notifications.dispatch-delay-ms:2000}",
            fixedDelayString = "${lancerpick.notifications.dispatch-delay-ms:2000}")
    void dispatch() {
        dispatcher.dispatchDue(100);
    }
}
