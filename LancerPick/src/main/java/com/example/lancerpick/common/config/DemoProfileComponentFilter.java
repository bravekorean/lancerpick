package com.example.lancerpick.common.config;

import java.util.List;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

/**
 * demo 프로필의 컴포넌트 스캔 범위. demo는 DB 없이 공통 웹·보안({@code common})과 예시 API({@code demo})만 띄우므로 그 밖의
 * 기능 패키지는 스캔하지 않는다. 기능 클래스마다 {@code @Profile("!demo")}를 붙이던 방식을 대신한다.
 * 스케줄러·메일·외부 결제·배치·웹소켓 설정은 이 필터와 별개로 {@code @Profile("!demo")}를 유지한다(직접 구성해도 demo에서 켜지지 않게).
 * {@link DemoProfileInitializer}가 demo 프로필일 때만 Bean으로 등록하며, {@code @SpringBootApplication}의 TypeExcludeFilter가 찾아 쓴다.
 */
public final class DemoProfileComponentFilter extends TypeExcludeFilter {
    static final String APPLICATION_PACKAGE = "com.example.lancerpick.";
    static final List<String> DEMO_PACKAGES = List.of(APPLICATION_PACKAGE + "common.", APPLICATION_PACKAGE + "demo.");

    @Override
    public boolean match(MetadataReader metadataReader, MetadataReaderFactory metadataReaderFactory) {
        return excludes(metadataReader.getClassMetadata().getClassName());
    }

    static boolean excludes(String className) {
        return className.startsWith(APPLICATION_PACKAGE)
                && DEMO_PACKAGES.stream().noneMatch(className::startsWith);
    }

    @Override
    public boolean equals(Object other) {
        return other != null && getClass() == other.getClass();
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
