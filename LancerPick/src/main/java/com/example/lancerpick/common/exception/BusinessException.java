package com.example.lancerpick.common.exception;

import java.util.List;
import org.springframework.http.HttpStatus;

/** 기능 Service·Entity에서 throw하고 공통 Advice에서 HTTP 응답으로 변환한다. 상태는 {@link ErrorCode}가 정한다. */
public class BusinessException extends RuntimeException {
    private final ErrorCode errorCode;
    private final List<ApiError.FieldError> fieldErrors;

    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode, message, List.of());
    }

    /** 어느 입력 항목이 실패했는지 알려 줄 때만 쓴다. 입력 원문은 넣지 않는다. */
    public BusinessException(ErrorCode errorCode, String message, List<ApiError.FieldError> fieldErrors) {
        super(message);
        this.errorCode = errorCode;
        this.fieldErrors = List.copyOf(fieldErrors);
    }

    public List<ApiError.FieldError> fieldErrors() {
        return fieldErrors;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public HttpStatus status() {
        return errorCode.status();
    }

    public String code() {
        return errorCode.name();
    }
}
