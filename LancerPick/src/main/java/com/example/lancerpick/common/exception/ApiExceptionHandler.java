package com.example.lancerpick.common.exception;

import com.example.lancerpick.common.transaction.RequestCommitTracker;
import com.example.lancerpick.common.web.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ApiError> business(BusinessException exception, HttpServletRequest request) {
        if (exception.errorCode() == ErrorCode.RESOURCE_BUSY) {
            return ResponseEntity.status(exception.status())
                    .header(HttpHeaders.RETRY_AFTER, "1")
                    .body(new ApiError(
                            exception.code(), exception.getMessage(), List.of(), TraceIdFilter.traceId(request)));
        }
        return error(exception.status(), exception.code(), exception.getMessage(), exception.fieldErrors(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException exception, HttpServletRequest request) {
        var fields = exception.getBindingResult().getFieldErrors().stream()
                .map(e -> new ApiError.FieldError(e.getField(), "INVALID_VALUE", "입력값을 확인해 주세요."))
                .toList();
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "입력값을 확인해 주세요.", fields, request);
    }

    @ExceptionHandler({
        MethodArgumentTypeMismatchException.class,
        HttpMessageNotReadableException.class,
        HandlerMethodValidationException.class,
        MissingServletRequestParameterException.class
    })
    ResponseEntity<ApiError> invalidInput(Exception exception, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "입력 형식과 범위를 확인해 주세요.", List.of(), request);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    ResponseEntity<ApiError> notFound(Exception exception, HttpServletRequest request) {
        return error(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "요청한 대상을 찾을 수 없습니다.", List.of(), request);
    }

    /**
     * 클라이언트가 보낸 요청 형식 문제는 서버 오류(500)가 아니다. ERROR 로그도 남기지 않는다.
     * 406: Accept가 응답 형식과 맞지 않음(예: PDF 주소에 application/json만 요청).
     * 405: 경로가 지원하지 않는 HTTP 메서드. 415: 지원하지 않는 요청 본문 형식(Content-Type).
     * 406에서 클라이언트가 JSON도 받지 않으면 이 본문을 쓸 수 없어, Spring 기본 처리기가 본문 없는 406으로 응답한다.
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ApiError> notAcceptable(HttpMediaTypeNotAcceptableException exception, HttpServletRequest request) {
        return error(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE", "요청한 응답 형식을 제공할 수 없습니다.", List.of(), request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ApiError> methodNotAllowed(
            HttpRequestMethodNotSupportedException exception, HttpServletRequest request) {
        var response =
                error(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "지원하지 않는 요청 방식입니다.", List.of(), request);
        var allowed = exception.getSupportedHttpMethods();
        if (allowed == null || allowed.isEmpty()) return response;
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .allow(allowed.toArray(HttpMethod[]::new))
                .body(response.getBody());
    }

    /** 멀티파트 한도(spring.servlet.multipart.*) 초과. 업로드 슬롯 필터가 Content-Length로 먼저 거르지만 파트별 한도도 같은 응답을 쓴다. */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    ResponseEntity<ApiError> payloadTooLarge(Exception exception, HttpServletRequest request) {
        return error(
                HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE", "파일이 너무 커요. 크기 제한을 확인해 주세요.", List.of(), request);
    }

    /** 멀티파트 형식 오류(파트 누락·잘린 본문). 클라이언트 입력 문제이므로 400으로 답한다. */
    @ExceptionHandler({
        org.springframework.web.multipart.MultipartException.class,
        org.springframework.web.multipart.support.MissingServletRequestPartException.class
    })
    ResponseEntity<ApiError> invalidMultipart(Exception exception, HttpServletRequest request) {
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "업로드 요청 형식을 확인해 주세요.", List.of(), request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMediaType(
            HttpMediaTypeNotSupportedException exception, HttpServletRequest request) {
        return error(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "UNSUPPORTED_MEDIA_TYPE",
                "지원하지 않는 요청 본문 형식입니다.",
                List.of(),
                request);
    }

    /**
     * 행 잠금 대기 한도 초과·교착 상태. 실패한 트랜잭션은 롤백되지만, 같은 요청에서 앞서 커밋된 트랜잭션이 있는지에 따라 나눈다.
     * <ul>
     *   <li>앞서 커밋된 쓰기 트랜잭션이 없음(주문 결제처럼 요청 하나가 트랜잭션 하나인 명령, 다단계 명령의 첫 단계 실패):
     *       아무것도 반영되지 않은 것이 확실하므로 409 {@code RESOURCE_BUSY}와 {@code Retry-After: 1}로 응답한다.
     *   <li>앞서 커밋된 쓰기 트랜잭션이 있음(충전 승인의 준비 커밋 뒤, 관리자 재처리의 감사 시작 커밋 뒤 등): 앞 단계가
     *       남았으므로 "반영되지 않음"이라고 말할 수 없다. 503 {@code RESULT_UNCONFIRMED}로 응답하고, 프런트는 5xx 공통
     *       규칙대로 결과 불명으로 다룬다. 자동 재시도를 권하지 않도록 {@code Retry-After}는 보내지 않는다.
     * </ul>
     * 커밋 여부는 {@link RequestCommitTracker}가 트랜잭션 관리자에서 기록한다.
     */
    @ExceptionHandler({
        PessimisticLockingFailureException.class,
        jakarta.persistence.LockTimeoutException.class,
        jakarta.persistence.PessimisticLockException.class
    })
    ResponseEntity<ApiError> resourceBusy(Exception exception, HttpServletRequest request) {
        boolean earlierCommit = RequestCommitTracker.writeCommitAttempted(request);
        log.warn(
                "Lock wait failed traceId={} type={} earlierCommit={}",
                TraceIdFilter.traceId(request),
                exception.getClass().getName(),
                earlierCommit);
        if (earlierCommit) {
            return error(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "RESULT_UNCONFIRMED",
                    "같은 대상을 다른 요청이 처리하고 있어 요청을 끝까지 처리하지 못했습니다. 일부 단계는 이미 반영됐을 수 있으니 현재 상태를 먼저 확인해 주세요.",
                    List.of(),
                    request);
        }
        var body = new ApiError(
                "RESOURCE_BUSY",
                "같은 대상을 다른 요청이 처리하고 있어 이번 요청은 반영되지 않았습니다. 잠시 후 다시 시도해 주세요.",
                List.of(),
                TraceIdFilter.traceId(request));
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(body);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception exception, HttpServletRequest request) {
        // 비밀번호·세션·요청 본문과 예외 메시지는 기록하지 않는다.
        log.error(
                "Unhandled failure traceId={} type={}",
                TraceIdFilter.traceId(request),
                exception.getClass().getName());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "처리 중 오류가 발생했습니다.", List.of(), request);
    }

    private ResponseEntity<ApiError> error(
            HttpStatus status,
            String code,
            String message,
            List<ApiError.FieldError> fields,
            HttpServletRequest request) {
        return ResponseEntity.status(status).body(new ApiError(code, message, fields, TraceIdFilter.traceId(request)));
    }
}
