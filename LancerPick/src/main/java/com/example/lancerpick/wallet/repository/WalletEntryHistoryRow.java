package com.example.lancerpick.wallet.repository;

import com.example.lancerpick.wallet.entity.WalletEntryType;
import java.time.LocalDateTime;

/**
 * Entity를 HTTP 응답에 직접 사용하지 않고 필요한 조회 컬럼만 가져오는 내부 projection.
 * createdAt은 DB에 저장된 UTC LocalDateTime 원문이며, 응답 변환에서 UTC offset을 붙인다.
 */
public record WalletEntryHistoryRow(
        Long id, WalletEntryType type, long amountDelta, long balanceAfter, Long orderId,
        LocalDateTime createdAt) {}
