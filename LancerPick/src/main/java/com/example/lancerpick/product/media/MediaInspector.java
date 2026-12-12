package com.example.lancerpick.product.media;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 업로드 파일의 형식을 확장자가 아니라 내용(매직 바이트)으로 판정한다. 사진은 헤더에서 가로·세로만 읽고 전체 디코딩은 하지 않아 서버 CPU를
 * 거의 쓰지 않는다. SVG·GIF·HTML·실행 파일은 받지 않는다.
 */
public final class MediaInspector {
    static final int HEADER_BYTES = 64 * 1024;

    /** 판정 결과. contentType은 DB 표시용, servedType은 실제 응답·저장소 객체의 Content-Type이다. */
    public record Detected(String contentType, String servedType) {}

    private static final Map<String, Set<String>> ATTACHMENT_EXTENSIONS = Map.of(
            "pdf", Set.of("pdf"),
            "zip", Set.of("zip", "docx", "xlsx", "pptx", "hwpx"),
            "ole", Set.of("hwp"),
            "jpeg", Set.of("jpg", "jpeg"),
            "png", Set.of("png"),
            "text", Set.of("txt"));

    private static final Map<String, String> ATTACHMENT_TYPES = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("zip", "application/zip"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("hwpx", "application/hwp+zip"),
            Map.entry("hwp", "application/x-hwp"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("png", "image/png"),
            Map.entry("txt", "text/plain"));

    private MediaInspector() {}

    public static Optional<Detected> inspect(ProductMediaKind kind, Path file, String originalName) throws IOException {
        byte[] header;
        try (InputStream input = Files.newInputStream(file)) {
            header = input.readNBytes(HEADER_BYTES);
        }
        return kind == ProductMediaKind.IMAGE ? image(header) : attachment(header, originalName);
    }

    static Optional<Detected> image(byte[] h) {
        String type = imageType(h);
        if (type == null) return Optional.empty();
        int[] size = switch (type) {
            case "image/png" -> pngSize(h);
            case "image/jpeg" -> jpegSize(h);
            default -> webpSize(h);
        };
        if (size == null
                || size[0] < 1
                || size[1] < 1
                || size[0] > ProductMediaPolicy.MAX_IMAGE_DIMENSION
                || size[1] > ProductMediaPolicy.MAX_IMAGE_DIMENSION) return Optional.empty();
        return Optional.of(new Detected(type, type));
    }

    static Optional<Detected> attachment(byte[] h, String originalName) {
        String extension = extension(originalName);
        if (extension == null) return Optional.empty();
        String family = family(h);
        if (family == null || !ATTACHMENT_EXTENSIONS.get(family).contains(extension)) return Optional.empty();
        // 첨부는 형식과 관계없이 내려받기 전용으로 제공한다(브라우저가 열어 실행하지 않게).
        return Optional.of(new Detected(ATTACHMENT_TYPES.get(extension), "application/octet-stream"));
    }

    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return null;
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ATTACHMENT_TYPES.containsKey(extension) ? extension : null;
    }

    private static String family(byte[] h) {
        if (starts(h, 0x25, 0x50, 0x44, 0x46, 0x2D)) return "pdf"; // %PDF-
        if (starts(h, 0x50, 0x4B, 0x03, 0x04) || starts(h, 0x50, 0x4B, 0x05, 0x06)) return "zip";
        if (starts(h, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) return "ole";
        String image = imageType(h);
        if ("image/jpeg".equals(image)) return "jpeg";
        if ("image/png".equals(image)) return "png";
        if (image == null && isText(h)) return "text";
        return null;
    }

    /** 앞부분에 NUL이 없고 UTF-8로 읽히면 텍스트로 본다. 마지막 글자가 잘렸을 수 있어 끝의 미완성 바이트는 허용한다. */
    private static boolean isText(byte[] h) {
        if (h.length == 0) return false;
        for (byte b : h) if (b == 0) return false;
        var decoder = java.nio.charset.StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        var in = java.nio.ByteBuffer.wrap(h);
        var out = java.nio.CharBuffer.allocate(h.length);
        var result = decoder.decode(in, out, false);
        return !result.isError() && in.remaining() < 4;
    }

    private static String imageType(byte[] h) {
        if (starts(h, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (starts(h, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        if (h.length >= 12
                && starts(h, 0x52, 0x49, 0x46, 0x46)
                && h[8] == 'W'
                && h[9] == 'E'
                && h[10] == 'B'
                && h[11] == 'P') return "image/webp";
        return null;
    }

    private static int[] pngSize(byte[] h) {
        // 8바이트 서명 뒤 첫 청크가 IHDR여야 한다.
        if (h.length < 24 || h[12] != 'I' || h[13] != 'H' || h[14] != 'D' || h[15] != 'R') return null;
        long w = u32be(h, 16);
        long ht = u32be(h, 20);
        if (w > Integer.MAX_VALUE || ht > Integer.MAX_VALUE) return null;
        return new int[] {(int) w, (int) ht};
    }

    private static int[] jpegSize(byte[] h) {
        int i = 2;
        while (i + 9 < h.length) {
            if ((h[i] & 0xFF) != 0xFF) return null;
            int marker = h[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                i += 2;
                continue;
            }
            int length = ((h[i + 2] & 0xFF) << 8) | (h[i + 3] & 0xFF);
            if (length < 2) return null;
            boolean sof = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (sof) {
                int height = ((h[i + 5] & 0xFF) << 8) | (h[i + 6] & 0xFF);
                int width = ((h[i + 7] & 0xFF) << 8) | (h[i + 8] & 0xFF);
                return new int[] {width, height};
            }
            if (marker == 0xDA || marker == 0xD9) return null; // 크기 정보 전에 영상 데이터가 시작됨
            i += 2 + length;
        }
        return null;
    }

    private static int[] webpSize(byte[] h) {
        if (h.length < 30) return null;
        String chunk = new String(h, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        return switch (chunk) {
            case "VP8X" -> new int[] {u24le(h, 24) + 1, u24le(h, 27) + 1};
            case "VP8L" -> {
                if ((h[20] & 0xFF) != 0x2F) yield null;
                long bits = (h[21] & 0xFFL) | (h[22] & 0xFFL) << 8 | (h[23] & 0xFFL) << 16 | (h[24] & 0xFFL) << 24;
                yield new int[] {(int) (bits & 0x3FFF) + 1, (int) ((bits >> 14) & 0x3FFF) + 1};
            }
            case "VP8 " -> {
                if ((h[23] & 0xFF) != 0x9D || (h[24] & 0xFF) != 0x01 || (h[25] & 0xFF) != 0x2A) yield null;
                yield new int[] {u16le(h, 26) & 0x3FFF, u16le(h, 28) & 0x3FFF};
            }
            default -> null;
        };
    }

    private static boolean starts(byte[] h, int... prefix) {
        if (h.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if ((h[i] & 0xFF) != prefix[i]) return false;
        return true;
    }

    private static long u32be(byte[] h, int i) {
        return (h[i] & 0xFFL) << 24 | (h[i + 1] & 0xFFL) << 16 | (h[i + 2] & 0xFFL) << 8 | (h[i + 3] & 0xFFL);
    }

    private static int u24le(byte[] h, int i) {
        return (h[i] & 0xFF) | (h[i + 1] & 0xFF) << 8 | (h[i + 2] & 0xFF) << 16;
    }

    private static int u16le(byte[] h, int i) {
        return (h[i] & 0xFF) | (h[i + 1] & 0xFF) << 8;
    }
}
