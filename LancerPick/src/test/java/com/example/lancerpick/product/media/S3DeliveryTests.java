package com.example.lancerpick.product.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.example.lancerpick.common.file.S3FileStorage;
import com.example.lancerpick.common.security.CurrentMemberId;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * 운영 S3 경로의 응답·캐시 규칙. 실제 버킷에는 연결하지 않는다(서명은 로컬 계산, putObject는 가짜 클라이언트). 실제 S3 연동은 배포 환경에서
 * 확인한다.
 */
class S3DeliveryTests {
    static final String ID = "0f8fad5b-d9cb-469f-a165-70867728950e";

    static S3Presigner presigner() {
        return S3Presigner.builder()
                .region(Region.AP_NORTHEAST_2)
                .credentialsProvider(
                        StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDEXAMPLE", "test-secret")))
                .build();
    }

    @Test
    void imageRedirectIsNotCacheableAndSignedForTenMinutes() {
        var storage = new S3FileStorage(mock(S3Client.class), presigner(), "lancerpick-media");
        var access = mock(ProductMediaAccess.class);
        when(access.image(any(), any()))
                .thenReturn(new MediaViewRow(
                        ID,
                        1L,
                        ProductMediaKind.IMAGE,
                        ProductMediaStatus.ATTACHED,
                        3L,
                        1L,
                        false,
                        "ON_SALE",
                        "사진.webp",
                        "image/webp",
                        1000));
        var controller = new ProductMediaController(
                mock(ProductMediaUploadService.class),
                access,
                mock(AttachmentStreamer.class),
                storage,
                new CurrentMemberId());
        var response = controller.image(null, ID);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var location = response.getHeaders().getLocation().toString();
        assertThat(location)
                .startsWith("https://lancerpick-media.s3.ap-northeast-2.amazonaws.com/product-media/" + ID)
                .contains("X-Amz-Expires=600")
                // S3 응답도 캐시하지 않아 만료 직전에 받은 사진이 10분 뒤까지 남지 않는다.
                .contains("response-cache-control=no-store");
    }

    @Test
    void imageObjectsAreStoredPrivateEncryptedUncachedAndNoOverwrite() throws Exception {
        var client = mock(S3Client.class);
        var storage = new S3FileStorage(client, presigner(), "lancerpick-media");
        var file = Files.createTempFile("s3-put", ".webp");
        Files.write(file, new byte[] {1, 2, 3});
        storage.put("product-media/" + ID, file, 3, "image/webp", ProductMediaPolicy.STORED_CACHE_CONTROL);
        var request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().cacheControl()).isEqualTo("no-store");
        assertThat(request.getValue().contentType()).isEqualTo("image/webp");
        assertThat(request.getValue().serverSideEncryption()).isEqualTo(ServerSideEncryption.AES256);
        assertThat(request.getValue().ifNoneMatch()).isEqualTo("*");
        Files.deleteIfExists(file);
    }

    @Test
    void anyPutFailureIsReportedAsIoFailure() throws Exception {
        var client = mock(S3Client.class);
        var storage = new S3FileStorage(client, presigner(), "lancerpick-media");
        var file = Files.createTempFile("s3-put", ".webp");
        Files.write(file, new byte[] {1});
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(software.amazon.awssdk.services.s3.model.S3Exception.builder()
                        .statusCode(503)
                        .message("Slow Down")
                        .build());
        assertThatThrownBy(() -> storage.put("product-media/" + ID, file, 1, "image/webp", "no-store"))
                .isInstanceOf(java.io.IOException.class);
        reset(client);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("Connection reset"));
        assertThatThrownBy(() -> storage.put("product-media/" + ID, file, 1, "image/webp", "no-store"))
                .isInstanceOf(java.io.IOException.class);
        Files.deleteIfExists(file);
    }

    @Test
    void storageKeysOutsideTheMediaPrefixAreRejected() throws Exception {
        var storage = new S3FileStorage(mock(S3Client.class), presigner(), "lancerpick-media");
        assertThat(storage.presignedGet("order-media/" + ID, ProductMediaPolicy.IMAGE_URL_TTL)
                        .orElseThrow()
                        .getPath())
                .endsWith("/order-media/" + ID);
        assertThatThrownBy(() -> storage.delete("order-media/../" + ID)).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> storage.delete("../secrets")).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> storage.delete("product-media/" + ID + "/../x"))
                .isInstanceOf(java.io.IOException.class);
    }
}
