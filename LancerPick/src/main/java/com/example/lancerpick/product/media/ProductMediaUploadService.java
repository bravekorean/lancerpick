package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.file.FileStorage;
import com.example.lancerpick.common.file.StorageOutcomeUnknownException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 사진·첨부 업로드. 순서: (요청 수신은 {@link ProductMediaUploadLimitFilter}의 슬롯 안) → 임시 파일로 옮겨 형식·크기·해시 검사 → 짧은
 * 트랜잭션으로 UPLOADING 행 저장 → 트랜잭션 밖에서 저장소 업로드 → 짧은 트랜잭션으로 TEMP. 확정 실패만 DELETING으로 바꾸고 결과 불명은 UPLOADING으로 둔다. 행을 먼저 만들므로 저장소에 행 없는 고아 파일이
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
            String publicId = transactions.reserve(memberId, kind, name, detected.contentType(), size, sha256);
            try {
                storage.put(
                        ProductMedia.storageKey(publicId),
                        temporary,
                        size,
                        detected.servedType(),
                        ProductMediaPolicy.STORED_CACHE_CONTROL);
            } catch (StorageOutcomeUnknownException | RuntimeException unknown) {
                // 저장됐는지 알 수 없다. 늦게 저장될 수 있으므로 UPLOADING으로 남기고 청소 작업(1시간 뒤)에 맡긴다.
                log.warn(
                        "Product media store outcome unknown code=FILE_STORAGE_UNAVAILABLE type={}",
                        unknown.getClass().getSimpleName());
                throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일 저장 결과를 확인하지 못했어요. 다시 올려 주세요.");
            } catch (IOException rejected) {
                // 저장되지 않은 것이 확실하다. 바로 삭제 대상으로 확정한다.
                log.warn(
                        "Product media store failed code=FILE_STORAGE_UNAVAILABLE type={}",
                        rejected.getClass().getSimpleName());
                try {
                    transactions.markUploadFailed(publicId);
                } catch (RuntimeException ignored) {
                    // UPLOADING으로 남으면 청소 작업이 1시간 뒤 지운다.
                }
                throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "파일을 저장하지 못했어요. 잠시 후 다시 올려 주세요.");
            }
            if (!transactions.markUploaded(publicId))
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
