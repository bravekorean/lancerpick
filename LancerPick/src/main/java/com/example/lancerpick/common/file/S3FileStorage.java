package com.example.lancerpick.common.file;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * 운영 저장소. 비공개 버킷에 SSE-S3로 저장하고, 자격 증명은 SDK 기본 공급자(EC2 IAM 역할)에서 얻는다. 액세스 키를 설정에 두지 않는다.
 * 서명 URL 생성은 로컬 계산이라 S3 호출이 없다.
 */
public class S3FileStorage implements FileStorage {
    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;

    public S3FileStorage(S3Client client, S3Presigner presigner, String bucket) {
        if (bucket == null || bucket.isBlank()) throw new IllegalArgumentException("S3 bucket is required");
        this.client = client;
        this.presigner = presigner;
        this.bucket = bucket;
    }

    @Override
    public void put(String key, Path source, long size, String contentType, String cacheControl) throws IOException {
        var request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(FileStorage.requireKey(key))
                .contentType(contentType)
                .contentLength(size)
                .cacheControl(cacheControl)
                .serverSideEncryption(ServerSideEncryption.AES256)
                // 같은 키가 이미 있으면 412로 실패한다(덮어쓰기 금지).
                .ifNoneMatch("*")
                .build();
        try {
            client.putObject(request, RequestBody.fromFile(source));
        } catch (SdkException failure) {
            // 마지막 응답이 오류여도 SDK 재시도 중 앞선 시도가 저장됐을 수 있다. 호출자는 저장 여부를 단정하지 않는다.
            throw new IOException("S3 put failed", failure);
        }
    }

    @Override
    public void delete(String key) throws IOException {
        try {
            // S3 DeleteObject는 없는 키에도 성공으로 답한다.
            client.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(FileStorage.requireKey(key))
                    .build());
        } catch (SdkException failure) {
            throw new IOException("S3 delete failed", failure);
        }
    }

    @Override
    public InputStream open(String key) throws IOException {
        try {
            return client.getObject(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(FileStorage.requireKey(key))
                    .build());
        } catch (SdkException failure) {
            throw new IOException("S3 get failed", failure);
        }
    }

    @Override
    public Optional<URI> presignedGet(String key, Duration ttl) {
        try {
            var get = GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(FileStorage.requireKey(key))
                    // 서명 URL 응답도 캐시하지 않는다. 접근 유예의 총상한을 서명 유효 시간(10분)으로 둔다.
                    .responseCacheControl("no-store")
                    .build();
            var presigned = presigner.presignGetObject(GetObjectPresignRequest.builder()
                    .signatureDuration(ttl)
                    .getObjectRequest(get)
                    .build());
            return Optional.of(presigned.url().toURI());
        } catch (IOException | java.net.URISyntaxException | SdkException failure) {
            throw new IllegalStateException("Presign failed", failure);
        }
    }
}
