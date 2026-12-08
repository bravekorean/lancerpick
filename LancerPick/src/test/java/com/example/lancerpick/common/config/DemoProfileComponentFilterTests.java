package com.example.lancerpick.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

/** demo 프로필은 DB 없이 공통 웹·보안과 예시 API만 등록한다. 기능 패키지 Bean이 섞이면 DB 없는 실행이 깨진다. */
@SpringBootTest
@ActiveProfiles("demo")
class DemoProfileComponentFilterTests {
    @Autowired
    ApplicationContext context;

    @Test
    void registersOnlyCommonAndDemoBeans() {
        var applicationBeans = new TreeSet<String>();
        for (String name : context.getBeanDefinitionNames()) {
            var type = context.getType(name);
            if (type != null && type.getName().startsWith("com.example.lancerpick.")) {
                applicationBeans.add(type.getName().replaceAll("\\$\\$.*", ""));
            }
        }
        assertThat(applicationBeans)
                .as(applicationBeans.toString())
                .containsExactlyInAnyOrder(
                        "com.example.lancerpick.LancerPickApplication",
                        "com.example.lancerpick.common.config.TimeConfig",
                        "com.example.lancerpick.common.exception.ApiExceptionHandler",
                        "com.example.lancerpick.common.security.CsrfController",
                        "com.example.lancerpick.common.security.CurrentMemberId",
                        "com.example.lancerpick.common.security.PasswordEncoderConfig",
                        "com.example.lancerpick.common.security.SecurityConfig",
                        "com.example.lancerpick.common.security.SecurityErrorWriter",
                        "com.example.lancerpick.common.transaction.RequestCommitTracker",
                        "com.example.lancerpick.common.web.TraceIdFilter",
                        "com.example.lancerpick.demo.controller.DemoCatalogController",
                        "com.example.lancerpick.demo.service.DemoCatalogService");
        assertThat(context.getBean("demoProfileComponentFilter")).isInstanceOf(DemoProfileComponentFilter.class);
    }

    @Test
    void excludesOnlyFeaturePackages() {
        assertThat(DemoProfileComponentFilter.excludes("com.example.lancerpick.order.service.OrderQueryService"))
                .isTrue();
        assertThat(DemoProfileComponentFilter.excludes("com.example.lancerpick.common.web.TraceIdFilter"))
                .isFalse();
        assertThat(DemoProfileComponentFilter.excludes("com.example.lancerpick.demo.service.DemoCatalogService"))
                .isFalse();
        assertThat(DemoProfileComponentFilter.excludes("org.springframework.web.SomeConfig"))
                .isFalse();
    }
}
