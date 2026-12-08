package com.example.lancerpick.common.config;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Profiles;

/** demo 프로필일 때만 {@link DemoProfileComponentFilter}를 컴포넌트 스캔 전에 등록한다. META-INF/spring.factories로 연결한다. */
public class DemoProfileInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        if (context.getEnvironment().acceptsProfiles(Profiles.of("demo"))) {
            context.getBeanFactory().registerSingleton("demoProfileComponentFilter", new DemoProfileComponentFilter());
        }
    }
}
