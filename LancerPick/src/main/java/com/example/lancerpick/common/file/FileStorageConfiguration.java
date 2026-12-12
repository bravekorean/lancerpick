package com.example.lancerpick.common.file;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** {@code lancerpick.file.storage}로 저장소 구현을 고른다. 기본은 로컬 폴더. DB 없는 demo 프로필에서는 만들지 않는다. */
@Configuration(proxyBeanMethods = false)
@org.springframework.context.annotation.Profile("!demo")
public class FileStorageConfiguration {
    static final java.time.Duration S3_API_CALL_TIMEOUT = java.time.Duration.ofMinutes(2);

    @Bean
    @ConditionalOnProperty(name = "lancerpick.file.storage", havingValue = "local", matchIfMissing = true)
    FileStorage localFileStorage(@Value("${lancerpick.file.local-root:${user.dir}/file}") String root) {
        return new LocalFileStorage(root);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "lancerpick.file.storage", havingValue = "s3")
    S3Client fileStorageS3Client(@Value("${lancerpick.file.s3.region}") String region) {
        // 호출 하나(재시도 포함)를 2분 안에 끝낸다. 결과 불명 업로드는 1시간 뒤 청소되므로, 그때 늦게 끝나는 PUT이 남지 않는다.
        return S3Client.builder()
                .region(Region.of(region))
                .overrideConfiguration(c -> c.apiCallTimeout(S3_API_CALL_TIMEOUT))
                .build();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "lancerpick.file.storage", havingValue = "s3")
    S3Presigner fileStorageS3Presigner(@Value("${lancerpick.file.s3.region}") String region) {
        return S3Presigner.builder().region(Region.of(region)).build();
    }

    @Bean
    @ConditionalOnProperty(name = "lancerpick.file.storage", havingValue = "s3")
    FileStorage s3FileStorage(
            S3Client fileStorageS3Client,
            S3Presigner fileStorageS3Presigner,
            @Value("${lancerpick.file.s3.bucket}") String bucket) {
        return new S3FileStorage(fileStorageS3Client, fileStorageS3Presigner, bucket);
    }
}
