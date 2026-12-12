package com.example.lancerpick.common.file;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 업로드 파일 저장소. 로컬 개발은 {@link LocalFileStorage}(백엔드 폴더의 file/), 운영은 {@link S3FileStorage}(비공개 버킷)를 쓴다.
 * 설정 {@code lancerpick.file.storage=local|s3}로 고른다.
 *
 * <p>키는 서버가 만든 {@code product-media/{UUID}} 또는 {@code order-media/{UUID}} 형식만 받는다. 클라이언트 파일 이름이나 경로는 키에 쓰지 않는다. 모든 구현은 같은
 * 키를 덮어쓰지 않고, 없는 키 삭제를 성공으로 본다(청소 작업이 같은 단계를 반복해도 안전하게).
 */
public interface FileStorage {
    Pattern KEY = Pattern.compile(
            "(?:product-media|order-media)/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /**
     * 검사를 마친 로컬 임시 파일을 저장한다. 같은 키가 이미 있으면 실패한다. 실패해도 저장되지 않았다고 단정할 수 없으므로(재시도 중 앞선 시도가
     * 늦게 저장될 수 있음) 호출자는 키를 추적 대상으로 남겨 두고 나중에 {@link #delete}로 정리한다.
     */
    void put(String key, Path source, long size, String contentType, String cacheControl) throws IOException;

    /** 없는 키도 성공으로 본다. */
    void delete(String key) throws IOException;

    /** 호출자가 닫아야 한다. 백엔드 스트리밍(첨부 파일, 로컬 사진)에 쓴다. */
    InputStream open(String key) throws IOException;

    /** 저장소가 직접 내려줄 수 있으면 짧은 서명 URL. 로컬 구현은 빈 값(백엔드가 스트리밍). */
    Optional<URI> presignedGet(String key, Duration ttl);

    static String requireKey(String key) throws IOException {
        if (key == null || !KEY.matcher(key).matches()) throw new IOException("Invalid storage key");
        return key;
    }
}
