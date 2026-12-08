package com.example.lancerpick.common.transaction;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 요청 처리 중 쓰기 트랜잭션이 커밋을 시도했는지 요청 속성에 기록한다.
 *
 * <p>충전 승인처럼 짧은 트랜잭션을 여러 번 잇는 명령은 뒤 단계가 잠금 대기에 실패해도 앞 단계가 이미 커밋돼 있을 수 있다.
 * 공통 예외 처리기는 이 기록으로 "아무것도 반영되지 않음"(409 RESOURCE_BUSY)과 "일부가 반영됐을 수 있음"(503
 * RESULT_UNCONFIRMED)을 나눈다. 명령마다 표시를 붙이지 않고 트랜잭션 관리자에서 자동으로 기록해, 새 다단계 명령도 따로
 * 손대지 않아도 같은 분류를 받는다.
 *
 * <ul>
 *   <li>새로 시작한 물리 트랜잭션만 센다. 바깥 트랜잭션에 참여한 경우는 바깥이 커밋될 때 센다.
 *   <li>읽기 전용 트랜잭션은 세지 않는다. 쓰기 트랜잭션은 실제로 바꾼 행이 없어도 센다(보수적으로 "반영됐을 수 있음").
 *   <li>커밋 자체가 실패한 경우도 센다. 커밋 실패는 반영 여부를 단정할 수 없다.
 *   <li>요청 스레드 밖(스케줄러·배치 작업 스레드)의 커밋은 요청 속성이 없어 기록하지 않는다.
 * </ul>
 *
 * <p>Spring Boot가 {@link TransactionExecutionListener} Bean을 자동 구성된 트랜잭션 관리자에 등록한다.
 */
@Component
public class RequestCommitTracker implements TransactionExecutionListener {
    static final String ATTRIBUTE = RequestCommitTracker.class.getName() + ".WRITE_COMMIT_ATTEMPTED";

    @Override
    public void afterCommit(TransactionExecution transaction, Throwable commitFailure) {
        if (!transaction.isNewTransaction() || transaction.isReadOnly()) return;
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes != null) {
            attributes.setAttribute(ATTRIBUTE, Boolean.TRUE, RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** 이 요청에서 쓰기 트랜잭션이 한 번이라도 커밋을 시도했으면 true. */
    public static boolean writeCommitAttempted(HttpServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(ATTRIBUTE));
    }
}
