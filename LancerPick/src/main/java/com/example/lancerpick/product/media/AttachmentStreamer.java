package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.file.FileStorage;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * 첨부 파일을 백엔드가 스트리밍한다(로컬·S3 공통). 다운로드 슬롯은 응답 스트림 복사가 끝나거나, 클라이언트 연결이 끊기거나, 저장소 오류가 날
 * 때까지 유지되고 어떤 경우에도 finally에서 반환된다. 요청 스레드에서 동기로 복사하므로 비동기 타임아웃 경로가 없다.
 */
@Component
public class AttachmentStreamer {
    private static final Logger log = LoggerFactory.getLogger(AttachmentStreamer.class);
    private static final int BUFFER = 8 * 1024;

    private final FileStorage storage;
    private final ConcurrencySlots slots;

    public AttachmentStreamer(
            FileStorage storage, @Value("${lancerpick.product-media.download-slots:8}") int downloadSlots) {
        this.storage = storage;
        this.slots = new ConcurrencySlots(downloadSlots);
    }

    ConcurrencySlots slots() {
        return slots;
    }

    public void stream(MediaViewRow row, HttpServletResponse response) {
        if (!slots.tryAcquire()) throw new BusinessException(ErrorCode.RESOURCE_BUSY, "내려받기 요청이 많아요. 잠시 후 다시 시도해 주세요.");
        try {
            InputStream input;
            try {
                input = storage.open(row.storageKey());
            } catch (IOException | RuntimeException failure) {
                log.warn(
                        "Product attachment open failed code=FILE_STORAGE_UNAVAILABLE type={}",
                        failure.getClass().getSimpleName());
                throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.");
            }
            try (input) {
                response.setStatus(HttpServletResponse.SC_OK);
                response.setContentType("application/octet-stream");
                response.setContentLengthLong(row.fileSize());
                response.setHeader(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(row.originalName(), StandardCharsets.UTF_8)
                                .build()
                                .toString());
                response.setHeader("X-Content-Type-Options", "nosniff");
                response.setHeader("Content-Security-Policy", "sandbox");
                response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
                copy(input, response.getOutputStream());
            } catch (IOException disconnected) {
                // 응답 머리가 이미 나갔으므로 오류 본문을 쓸 수 없다. 연결 끊김·저장소 읽기 실패 모두 여기서 끝낸다.
                log.debug(
                        "Product attachment stream ended early type={}",
                        disconnected.getClass().getSimpleName());
            }
        } finally {
            slots.release();
        }
    }

    static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[BUFFER];
        int read;
        while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        output.flush();
    }
}
