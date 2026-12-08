package com.example.lancerpick.common.exception;

import org.springframework.http.HttpStatus;

/** 기능 Service·Entity에서 throw하고 공통 Advice에서 HTTP 응답으로 변환한다. 상태는 {@link ErrorCode}가 정한다. */
public class BusinessException extends RuntimeException {
    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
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
