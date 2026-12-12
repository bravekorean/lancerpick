package com.example.lancerpick.common.file;

import java.io.IOException;

/**
 * 저장소 쓰기의 결과를 알 수 없는 실패(연결 끊김·타임아웃처럼 응답을 받지 못함). 객체가 나중에 저장됐을 수 있으므로 호출자는 즉시 삭제 대상으로
 * 확정하지 않는다. 저장소가 오류 응답을 준 확정 실패는 일반 {@link IOException}이다.
 */
public class StorageOutcomeUnknownException extends IOException {
    public StorageOutcomeUnknownException(String message, Throwable cause) {
        super(message, cause);
    }
}
