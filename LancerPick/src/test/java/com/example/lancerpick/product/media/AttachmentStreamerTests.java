package com.example.lancerpick.product.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.file.FileStorage;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/** 다운로드 슬롯이 응답 스트림이 끝날 때까지 유지되고, 성공·연결 끊김·저장소 오류 모두에서 반환되는지 확인한다. */
class AttachmentStreamerTests {
    static final MediaViewRow ROW = new MediaViewRow(
            "0f8fad5b-d9cb-469f-a165-70867728950e",
            1L,
            ProductMediaKind.ATTACHMENT,
            ProductMediaStatus.ATTACHED,
            9L,
            1L,
            false,
            "ON_SALE",
            "견적서 최종.pdf",
            "application/pdf",
            20_000);

    static class StubStorage implements FileStorage {
        InputStream next;
        IOException openFailure;
        final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void put(String key, Path source, long size, String contentType, String cacheControl) {}

        @Override
        public void delete(String key) {}

        @Override
        public InputStream open(String key) throws IOException {
            if (openFailure != null) throw openFailure;
            return new java.io.FilterInputStream(next) {
                @Override
                public void close() throws IOException {
                    closed.set(true);
                    super.close();
                }
            };
        }

        @Override
        public Optional<URI> presignedGet(String key, Duration ttl) {
            return Optional.empty();
        }
    }

    /** 첫 쓰기에서 클라이언트 연결 끊김을 흉내 낸다. 쓰기 시점에 슬롯이 잡혀 있었는지도 기록한다. */
    static class DisconnectingResponse extends MockHttpServletResponse {
        final AttachmentStreamer streamer;
        int availableDuringWrite = -1;

        DisconnectingResponse(AttachmentStreamer streamer) {
            this.streamer = streamer;
        }

        @Override
        public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {}

                @Override
                public void write(int b) throws IOException {
                    availableDuringWrite = streamer.slots().available();
                    throw new IOException("Broken pipe");
                }
            };
        }
    }

    @Test
    void successStreamsWithDownloadOnlyHeadersAndReturnsSlot() throws Exception {
        var storage = new StubStorage();
        storage.next = new ByteArrayInputStream(new byte[20_000]);
        var streamer = new AttachmentStreamer(storage, 8);
        var response = new MockHttpServletResponse();
        streamer.stream(ROW, response);
        assertThat(response.getContentAsByteArray()).hasSize(20_000);
        assertThat(response.getContentType()).isEqualTo("application/octet-stream");
        assertThat(response.getHeader("Content-Disposition"))
                .startsWith("attachment;")
                .contains("filename*=UTF-8''");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo("sandbox");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
        assertThat(storage.closed).isTrue();
        assertThat(streamer.slots().available()).isEqualTo(8);
    }

    @Test
    void clientDisconnectHoldsSlotWhileWritingThenReturnsIt() {
        var storage = new StubStorage();
        storage.next = new ByteArrayInputStream(new byte[20_000]);
        var streamer = new AttachmentStreamer(storage, 8);
        var response = new DisconnectingResponse(streamer);
        streamer.stream(ROW, response);
        assertThat(response.availableDuringWrite).isEqualTo(7);
        assertThat(storage.closed).isTrue();
        assertThat(streamer.slots().available()).isEqualTo(8);
    }

    @Test
    void storageReadFailureMidStreamReturnsSlot() {
        var storage = new StubStorage();
        storage.next = new InputStream() {
            int sent;

            @Override
            public int read() throws IOException {
                if (sent++ < 10) return 1;
                throw new IOException("S3 connection reset");
            }
        };
        var streamer = new AttachmentStreamer(storage, 8);
        streamer.stream(ROW, new MockHttpServletResponse());
        assertThat(streamer.slots().available()).isEqualTo(8);
    }

    @Test
    void storageOpenFailureAnswers503AndReturnsSlot() {
        var storage = new StubStorage();
        storage.openFailure = new IOException("S3 down");
        var streamer = new AttachmentStreamer(storage, 8);
        assertThatThrownBy(() -> streamer.stream(ROW, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(
                        BusinessException.class, e -> assertThat(e.code()).isEqualTo("FILE_STORAGE_UNAVAILABLE"));
        assertThat(streamer.slots().available()).isEqualTo(8);
    }

    @Test
    void exhaustedSlotsAnswerBusyWithoutOpeningStorage() {
        var storage = new StubStorage();
        storage.openFailure = new IOException("must not open");
        var streamer = new AttachmentStreamer(storage, 1);
        assertThat(streamer.slots().tryAcquire()).isTrue();
        assertThatThrownBy(() -> streamer.stream(ROW, new MockHttpServletResponse()))
                .isInstanceOfSatisfying(
                        BusinessException.class, e -> assertThat(e.code()).isEqualTo("RESOURCE_BUSY"));
        streamer.slots().release();
        assertThat(streamer.slots().available()).isEqualTo(1);
    }
}
