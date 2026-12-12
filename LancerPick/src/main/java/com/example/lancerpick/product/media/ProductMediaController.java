package com.example.lancerpick.product.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.file.FileStorage;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.common.security.CurrentMemberId;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * 판매글 사진·첨부 API.
 *
 * <ul>
 *   <li>업로드: 로그인·CSRF(헤더) 필요. 동시 업로드 한도는 {@link ProductMediaUploadLimitFilter}가 멀티파트 파싱 전에 건다.
 *   <li>사진 조회: 권한 확인 뒤 운영(S3)은 10분 서명 URL로 302(리다이렉트 응답은 no-store), 로컬은 직접 스트리밍.
 *   <li>첨부 조회: 권한 확인 뒤 로컬·운영 모두 백엔드 스트리밍, 내려받기 전용 헤더.
 * </ul>
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ProductMediaController {
    private final ProductMediaUploadService uploads;
    private final ProductMediaAccess access;
    private final AttachmentStreamer attachments;
    private final FileStorage storage;
    private final CurrentMemberId current;

    @PostMapping(value = "/product-media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ProductMediaUploadService.Uploaded> upload(
            Authentication auth, @RequestParam("kind") String kind, @RequestPart("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(uploads.upload(current.require(auth), kind, file));
    }

    @GetMapping("/product-media/{mediaId}")
    public ResponseEntity<?> image(Authentication auth, @PathVariable String mediaId) {
        var row = access.image(viewer(auth), mediaId);
        var signed = storage.presignedGet(row.storageKey(), ProductMediaPolicy.IMAGE_URL_TTL);
        if (signed.isPresent()) {
            // 리다이렉트 자체를 캐시하지 않아 숨김·제거 뒤에는 새 URL이 발급되지 않는다. 이미 받은 URL은 최대 10분 유효하다.
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(signed.get())
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        try {
            var input = storage.open(row.storageKey());
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(row.contentType()))
                    .contentLength(row.fileSize())
                    .header(
                            HttpHeaders.CACHE_CONTROL,
                            row.publiclyVisible() ? ProductMediaPolicy.IMAGE_CACHE_CONTROL : "private, no-store")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", "sandbox")
                    .body(new InputStreamResource(input));
        } catch (IOException failure) {
            throw new BusinessException(ErrorCode.FILE_STORAGE_UNAVAILABLE, "사진을 불러오지 못했어요.");
        }
    }

    @GetMapping("/products/{productId}/attachments/{mediaId}")
    public void attachment(
            Authentication auth,
            @PathVariable String productId,
            @PathVariable String mediaId,
            HttpServletResponse response) {
        attachments.stream(access.attachment(viewer(auth), productId, mediaId), response);
    }

    private static Long viewer(Authentication auth) {
        if (auth == null
                || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken
                || !(auth.getPrincipal() instanceof AuthenticatedMember member)) return null;
        return member.memberId();
    }
}
