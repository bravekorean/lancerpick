package com.example.lancerpick.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** ErrorCode 도입 전 각 throw 지점의 (코드, 상태) 쌍을 고정한다. 코드를 바꾸거나 상태를 옮기면 API 호환이 깨진다. */
class ErrorCodeTests {
    private static final Map<String, HttpStatus> BEFORE_ERROR_CODE = Map.ofEntries(
            Map.entry("ADMIN_ACTION_EXECUTION_STALE", HttpStatus.CONFLICT),
            Map.entry("ADMIN_ACTION_IN_PROGRESS", HttpStatus.CONFLICT),
            Map.entry("ADMIN_ACTION_NOT_ELIGIBLE", HttpStatus.CONFLICT),
            Map.entry("ADMIN_ACTION_NOT_FOUND", HttpStatus.NOT_FOUND),
            Map.entry("ADMIN_ACTION_REQUEST_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("ADMIN_ACTION_TARGET_NOT_FOUND", HttpStatus.NOT_FOUND),
            Map.entry("AUTHENTICATION_REQUIRED", HttpStatus.UNAUTHORIZED),
            Map.entry("AUTO_CONFIRM_DUE", HttpStatus.CONFLICT),
            Map.entry("BUYER_SECURITY_LOCKED", HttpStatus.CONFLICT),
            Map.entry("CANCELLATION_PENDING", HttpStatus.CONFLICT),
            Map.entry("CANCELLATION_REQUEST_REQUIRED", HttpStatus.CONFLICT),
            Map.entry("CATEGORY_IN_USE", HttpStatus.CONFLICT),
            Map.entry("CATEGORY_NAME_DUPLICATE", HttpStatus.CONFLICT),
            Map.entry("CHAT_CLOSED", HttpStatus.CONFLICT),
            Map.entry("CONTRACT_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("CONTRACT_FILE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
            Map.entry("CONTRACT_GENERATION_FAILED", HttpStatus.SERVICE_UNAVAILABLE),
            Map.entry("FILE_STORAGE_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
            Map.entry("CONTRACT_GENERATION_STALE", HttpStatus.CONFLICT),
            Map.entry("CONTRACT_MINIMUM_AMOUNT_NOT_MET", HttpStatus.CONFLICT),
            Map.entry("CONTRACT_NOT_FOUND", HttpStatus.NOT_FOUND),
            Map.entry("CONTRACT_NOT_SIGNED", HttpStatus.CONFLICT),
            Map.entry("CONTRACT_PAYMENT_NOT_READY", HttpStatus.CONFLICT),
            Map.entry("CURRENT_PASSWORD_INCORRECT", HttpStatus.BAD_REQUEST),
            Map.entry("DATA_INTEGRITY_ERROR", HttpStatus.INTERNAL_SERVER_ERROR),
            Map.entry("DELIVERY_ALREADY_SUBMITTED", HttpStatus.CONFLICT),
            Map.entry("DELIVERY_SEQUENCE_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("DISPLAY_NAME_CHANGE_NOT_ALLOWED", HttpStatus.CONFLICT),
            Map.entry("EMAIL_ALREADY_EXISTS", HttpStatus.CONFLICT),
            Map.entry("EMAIL_ALREADY_VERIFIED", HttpStatus.CONFLICT),
            Map.entry("EMAIL_VERIFICATION_INVALID", HttpStatus.BAD_REQUEST),
            Map.entry("FORBIDDEN", HttpStatus.FORBIDDEN),
            Map.entry("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT),
            Map.entry("INQUIRY_CLOSED", HttpStatus.CONFLICT),
            Map.entry("INQUIRY_NOT_CANCELLATION_REVIEW", HttpStatus.CONFLICT),
            Map.entry("INSUFFICIENT_BALANCE", HttpStatus.CONFLICT),
            Map.entry("MEDIA_QUOTA_EXCEEDED", HttpStatus.CONFLICT),
            Map.entry("MEDIA_UNAVAILABLE", HttpStatus.CONFLICT),
            Map.entry("INVALID_ADMIN_ACTION", HttpStatus.BAD_REQUEST),
            Map.entry("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED),
            Map.entry("INVALID_URL", HttpStatus.BAD_REQUEST),
            Map.entry("MEMBER_LOCKED", HttpStatus.FORBIDDEN),
            Map.entry("MEMBER_RESTRICTED", HttpStatus.FORBIDDEN),
            Map.entry("ORDER_POLICY_NOT_READY", HttpStatus.CONFLICT),
            Map.entry("ORDER_STATE_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("PASSWORD_RESET_TOKEN_INVALID", HttpStatus.BAD_REQUEST),
            Map.entry("PASSWORD_UNCHANGED", HttpStatus.BAD_REQUEST),
            Map.entry("PAYMENT_ALREADY_REFUNDED", HttpStatus.CONFLICT),
            Map.entry("PAYMENT_PROVIDER_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE),
            Map.entry("PRODUCT_NOT_ORDERABLE", HttpStatus.CONFLICT),
            Map.entry("PRODUCT_PRICE_BELOW_ORDER_MINIMUM", HttpStatus.BAD_REQUEST),
            Map.entry("PRODUCT_VERSION_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("REQUEST_ALREADY_RESOLVED", HttpStatus.CONFLICT),
            Map.entry("RESOURCE_BUSY", HttpStatus.CONFLICT),
            Map.entry("REQUEST_STILL_PENDING", HttpStatus.CONFLICT),
            Map.entry("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND),
            Map.entry("REVIEW_ALREADY_EXISTS", HttpStatus.CONFLICT),
            Map.entry("REVISION_ALREADY_USED", HttpStatus.CONFLICT),
            Map.entry("SANCTION_REQUEST_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("SELF_PURCHASE_NOT_ALLOWED", HttpStatus.CONFLICT),
            Map.entry("SELLER_PROFILE_REQUIRED", HttpStatus.FORBIDDEN),
            Map.entry("SIGNUP_EMAIL_TOKEN_INVALID", HttpStatus.BAD_REQUEST),
            Map.entry("TIMER_ADMIN_STOPPED", HttpStatus.CONFLICT),
            Map.entry("TIMER_NOT_ACTIVE", HttpStatus.CONFLICT),
            Map.entry("TIMER_NOT_ELIGIBLE", HttpStatus.CONFLICT),
            Map.entry("TOPUP_DISABLED", HttpStatus.SERVICE_UNAVAILABLE),
            Map.entry("TOPUP_PAYMENT_KEY_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("TOPUP_PAYMENT_MISMATCH", HttpStatus.BAD_GATEWAY),
            Map.entry("TOPUP_STATE_CONFLICT", HttpStatus.CONFLICT),
            Map.entry("TOPUP_TERMS_MISMATCH", HttpStatus.CONFLICT),
            Map.entry("VALIDATION_FAILED", HttpStatus.BAD_REQUEST));

    @Test
    void 오류_코드와_HTTP_상태가_도입_전_응답과_같다() {
        var actual = Arrays.stream(ErrorCode.values()).collect(Collectors.toMap(ErrorCode::name, ErrorCode::status));
        assertThat(actual).isEqualTo(BEFORE_ERROR_CODE);
    }

    @Test
    void 예외는_코드_이름과_상태_메시지를_그대로_노출한다() {
        var exception = new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "주문을 찾을 수 없습니다.");
        assertThat(exception.code()).isEqualTo("RESOURCE_NOT_FOUND");
        assertThat(exception.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(exception.getMessage()).isEqualTo("주문을 찾을 수 없습니다.");
    }
}
