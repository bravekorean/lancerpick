package com.example.lancerpick.product.media;

import com.example.lancerpick.order.media.OrderMediaCleanupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 판매글·납품·후기 파일 청소를 1시간마다 소량씩 실행한다. 테스트는 끄고 서비스를 직접 호출한다. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!demo")
@ConditionalOnProperty(name = "lancerpick.product-media.cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class ProductMediaCleanupConfiguration {
    private static final Logger log = LoggerFactory.getLogger(ProductMediaCleanupConfiguration.class);
    private final ProductMediaCleanupService cleanup;
    private final OrderMediaCleanupService orders;
    private final int batchSize;

    public ProductMediaCleanupConfiguration(
            ProductMediaCleanupService cleanup,
            OrderMediaCleanupService orders,
            @Value("${lancerpick.product-media.cleanup.batch-size:50}") int batchSize) {
        if (batchSize < 1 || batchSize > 200) throw new IllegalArgumentException("Invalid cleanup batch size");
        this.orders = orders;
        this.cleanup = cleanup;
        this.batchSize = batchSize;
    }

    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler productMediaCleanupScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("product-media-cleanup-");
        return scheduler;
    }

    @Scheduled(
            scheduler = "productMediaCleanupScheduler",
            initialDelayString = "${lancerpick.product-media.cleanup.delay-ms:3600000}",
            fixedDelayString = "${lancerpick.product-media.cleanup.delay-ms:3600000}")
    public void run() {
        try {
            var result = cleanup.cleanup(batchSize);
            if (result.removed() > 0 || result.failed() > 0)
                log.info("Product media cleanup removed={} failed={}", result.removed(), result.failed());
        } catch (RuntimeException failure) {
            log.warn(
                    "Product media cleanup deferred type={}", failure.getClass().getSimpleName());
        }
        try {
            var result = orders.cleanup(batchSize);
            if (result.removed() > 0 || result.failed() > 0)
                log.info("Order media cleanup removed={} failed={}", result.removed(), result.failed());
        } catch (RuntimeException failure) {
            log.warn("Order media cleanup deferred type={}", failure.getClass().getSimpleName());
        }
    }
}
