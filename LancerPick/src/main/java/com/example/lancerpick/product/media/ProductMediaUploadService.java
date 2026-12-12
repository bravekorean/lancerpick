package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.file.FileStorage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.function.Function;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 사진·첨부 업로드. 순서: (요청 수신은 {@link ProductMediaUploadLimitFilter}의 슬롯 안) → 임시 파일로 옮겨 형식·크기·해시 검사 → 짧은
 * 트랜잭션으로 UPLOADING 행 저장 → 트랜잭션 밖에서 저장소 업로드 → 짧은 트랜잭션으로 TEMP. 저장소 업로드가 실패하면 어떤 경우든 UPLOADING으로 두고 청소에 맡긴다. 행을 먼저 만들므로 저장소에 행 없는 고아 파일이
 * 생기지 않고, 결과가 불명확한 업로드는 UPLOADING으로 남아 청소 작업이 지운다.
 */
@Service
@RequiredArgsConstructor
public class ProductMediaUploadService {
    private static final Logger log = LoggerFactory.getLogger(ProductMediaUploadService.class);

    private final ProductMediaTransactions transactions;
    private final FileStorage storage;

    public record Uploaded(String id, String kind, String name, long size, String contentType) {}

    public Uploaded upload(long memberId, String rawKind, MultipartFile file) {
        ProductMediaKind kind = parseKind(rawKind);
        return store(
                storage,
                kind,
                file,
                (name, type, size, hash) -> transactions.reserve(memberId, kind, name, type, size, hash),
                ProductMedia::storageKey,
                transactions::markUploaded);
    }

    @FunctionalInterface
    public interface Reservation {
        String reserve(String name, String type, long size, byte[] hash);
    }

    public static Uploaded store(
            FileStorage storage,
            ProductMediaKind kind,
            MultipartFile file,
            Reservation reservation,
            Function<String, String> key,
            Predicate<String> markUploaded) {
        if (file == null || file.isEmpty()) throw invalid("올릴 파일을 선택해 주세요.");
        long limit = ProductMediaPolicy.maxBytes(kind);
        if (file.getSize() > limit) throw tooLarge(kind);
        String name = originalName(file.getOriginalFilename(), kind);
        Path temporary = null;
        try {
            temporary = Files.createTempFile("lancerpick-media-", ".upload");
            file.transferTo(temporary);
            long size = Files.size(temporary);
            if (size < 1) throw invalid("올릴 파일을 선택해 주세요.");
            if (size > limit) throw tooLarge(kind);
            var detected = MediaInspector.inspect(kind, temporary, name)
                    .orElseThrow(
                            () -> invalid(
                                    kind == ProductMediaKind.IMAGE
                                            ? "사진은 JPEG, PNG, WebP 형식이며 가로·세로 %d픽셀 이하만 올릴 수 있어요."
                                                    .formatted(ProductMediaPolicy.MAX_IMAGE_DIMENSION)
                                            : "첨부 파일은 PDF, ZIP, 워드·엑셀·파워포인트(docx·xlsx·pptx), 한글(hwp·hwpx), TXT, JPG, PNG만 올릴 수 있어요."));
            byte[] sha256 = sha256(temporary);
            String publicId = reservation.reserve(name, detected.contentType(), size, sha256);
            try {
                storage.put(
                        key.apply(publicId),
                        temporary,
                        size,
                        detected.servedType(),
                        ProductMediaPolicy.STORED_CACHE_CONTROL);
            } catch (IOException | RuntimeException failure) {
                // 실패 종류와 관계없이 저장 여부를 단정하지 않는다. SDK 재시도 중 앞선 시도가 늦게 저장될 수 있기 때문이다.
                // 행을 UPLOADING으로 남기면 청소 작업이 1시간 뒤 객체(있다면)와 행을 함께 지운다(삭제는 반복해도 안전).
                log.warn(
                        "Media store failed code=FILE_STORAGE_UNAVAILABLE type={}",
                        failure.getClass().getSimpleName());
                throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일을 저장하지 못했어요. 잠시 후 다시 올려 주세요.");
            }
            if (!markUploaded.test(publicId))
                throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일 저장 결과를 확인하지 못했어요. 다시 올려 주세요.");
            return new Uploaded(publicId, kind.name(), name, size, detected.contentType());
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일을 받지 못했어요. 잠시 후 다시 올려 주세요.");
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // 운영체제 임시 폴더 정리에 맡긴다.
                }
            }
        }
    }

    static ProductMediaKind parseKind(String raw) {
        if ("IMAGE".equals(raw)) return ProductMediaKind.IMAGE;
        if ("ATTACHMENT".equals(raw)) return ProductMediaKind.ATTACHMENT;
        throw invalid("파일 종류를 확인해 주세요.");
    }

    /**
     * 표시용 원래 이름. 경로 부분·제어 문자·양 끝 공백과 점을 없애고 NFC로 맞춘 뒤 255자로 자른다(확장자는 남긴다). 저장소 키에는 쓰지 않는다.
     */
    static String originalName(String raw, ProductMediaKind kind) {
        String name = raw == null ? "" : raw;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        name = Normalizer.normalize(name, Normalizer.Form.NFC);
        var cleaned = new StringBuilder();
        name.codePoints()
                .filter(c -> !Character.isISOControl(c)
                        && Character.getType(c) != Character.FORMAT
                        && Character.getType(c) != Character.SURROGATE
                        && Character.getType(c) != Character.UNASSIGNED)
                .forEach(cleaned::appendCodePoint);
        name = cleaned.toString().strip();
        while (name.startsWith(".")) name = name.substring(1).strip();
        if (name.isEmpty()) name = kind == ProductMediaKind.IMAGE ? "image" : "file";
        if (name.codePointCount(0, name.length()) > 255) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
            int keep = 255 - extension.length();
            name = name.substring(0, name.offsetByCodePoints(0, keep)) + extension;
        }
        return name;
    }

    private static byte[] sha256(Path file) throws IOException {
        try (InputStream input =
                new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
            return ((DigestInputStream) input).getMessageDigest().digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static BusinessException tooLarge(ProductMediaKind kind) {
        return invalid(kind == ProductMediaKind.IMAGE ? "사진은 한 장에 5MB 이하만 올릴 수 있어요." : "첨부 파일은 하나에 20MB 이하만 올릴 수 있어요.");
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
