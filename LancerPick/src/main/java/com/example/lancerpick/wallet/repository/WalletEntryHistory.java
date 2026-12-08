package com.example.lancerpick.wallet.repository;

import java.util.List;

public interface WalletEntryHistory {
    List<WalletEntryHistoryRow> findHistory(long memberId, int pageSize, long pageOffset);
}
