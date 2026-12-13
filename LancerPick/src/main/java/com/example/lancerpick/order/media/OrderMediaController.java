package com.example.lancerpick.order.media;

import com.example.lancerpick.common.exception.BusinessException;
import com.example.lancerpick.common.exception.ErrorCode;
import com.example.lancerpick.common.file.FileStorage;
import com.example.lancerpick.common.security.AuthenticatedMember;
import com.example.lancerpick.common.security.CurrentMemberId;
import com.example.lancerpick.product.media.ProductMediaPolicy;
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

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class OrderMediaController {
    private final OrderMediaUploadService uploads;
    private final OrderMediaAccess access;
    private final OrderMediaCleanupService cleanup;
    private final FileStorage storage;
    private final CurrentMemberId current;

    @PostMapping(value = "/orders/{orderId}/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<OrderMediaUploadService.Uploaded> upload(
            Authentication auth,
            @PathVariable long orderId,
            @RequestParam("purpose") OrderMediaPurpose purpose,
            @RequestPart("file") MultipartFile file) {
        if (purpose == OrderMediaPurpose.REQUEST)
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "납품 또는 후기 사진만 올릴 수 있습니다.");
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(uploads.upload(current.require(auth), orderId, purpose, file));
    }

    @PostMapping(value = "/order-media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<OrderMediaUploadService.Uploaded> requestPhoto(
            Authentication auth,
            @RequestParam long productId,
            @RequestParam OrderMediaPurpose purpose,
            @RequestPart("file") MultipartFile file) {
        if (purpose != OrderMediaPurpose.REQUEST)
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "구매 요청 사진만 올릴 수 있습니다.");
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(uploads.upload(current.require(auth), productId, purpose, file));
    }

    @GetMapping("/order-media/{mediaId}")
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

    @org.springframework.web.bind.annotation.DeleteMapping("/order-media/{mediaId}")
    public ResponseEntity<Void> delete(Authentication auth, @PathVariable String mediaId) {
        cleanup.discard(current.require(auth), mediaId);
        return ResponseEntity.noContent().build();
    }

    private static Long viewer(Authentication auth) {
        if (auth == null
                || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken
                || !(auth.getPrincipal() instanceof AuthenticatedMember member)) return null;
        return member.memberId();
    }
}
