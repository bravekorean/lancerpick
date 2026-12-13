package com.example.lancerpick.product.media;

import com.example.lancerpick.common.security.SecurityErrorWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ProductMediaWebConfiguration {
    /** Spring Boot SecurityFilterProperties.DEFAULT_FILTER_ORDER. 순서 회귀는 ProductMediaUploadLimitFilterTests가 확인한다. */
    static final int SECURITY_FILTER_ORDER = -100;

    /** 업로드 슬롯은 서버 전체 공유. 업로드 요청 수와 멀티파트 임시 디스크 사용량을 함께 제한한다. */
    @Bean
    ConcurrencySlots productMediaUploadSlots(@Value("${lancerpick.product-media.upload-slots:4}") int slots) {
        return new ConcurrencySlots(slots);
    }

    @Bean
    FilterRegistrationBean<ProductMediaUploadLimitFilter> productMediaUploadLimitFilter(
            ConcurrencySlots productMediaUploadSlots, SecurityErrorWriter errors) {
        var registration = new FilterRegistrationBean<>(new ProductMediaUploadLimitFilter(
                productMediaUploadSlots, errors, ProductMediaPolicy.REQUEST_MAX_BYTES));
        registration.addUrlPatterns(ProductMediaUploadLimitFilter.PATH, "/api/orders/*", "/api/order-media");
        // Spring Security 필터 체인(Boot 기본 등록 순서 -100) 바로 뒤. DispatcherServlet보다 앞이라 멀티파트 파싱 전이다.
        registration.setOrder(SECURITY_FILTER_ORDER + 1);
        return registration;
    }
}
