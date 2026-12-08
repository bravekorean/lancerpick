package com.example.lancerpick.wallet.repository;

import com.example.lancerpick.wallet.entity.WalletEntryType;
import java.time.LocalDateTime;

/**
 * 지갑 내역 응답에 필요한 값을 담는 내부 조회 결과. WalletEntry 엔티티와 연결된 주문 ID를 조회한 뒤 옮겨 담아
 * 엔티티를 HTTP 응답에 직접 쓰지 않는다.
 * createdAt은 DB에 저장된 UTC LocalDateTime 원문이며, 응답 변환에서 UTC offset을 붙인다.
 */
public record WalletEntryHistoryRow(
        Long id, WalletEntryType type, long amountDelta, long balanceAfter, Long orderId,
        LocalDateTime createdAt) {}
