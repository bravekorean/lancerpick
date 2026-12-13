package com.example.lancerpick.order.media;

import com.example.lancerpick.common.file.FileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 미연결·업로드 불명 파일 청소. 한 실행에서 먼저 이전 실행의 DELETING 행을 다시 처리하고, 남은 몫만큼 새 행을 DELETING으로 확정한다.
 * 각 행은 (1) DELETING 확정 → (2) 저장소 삭제(없는 키도 성공) → (3) 행 삭제 순서이며 모든 단계가 반복 실행에 안전하다.
 * (2)가 실패하면 delete_attempts만 늘리고 다음 실행에서 다시 시도한다. (3)이 실패하면 다음 실행에서 (2)가 파일 없음으로 성공하고 (3)을 다시 한다.
 */
@Service
public class OrderMediaCleanupService {
    private static final Logger log = LoggerFactory.getLogger(OrderMediaCleanupService.class);
    static final int WARN_ATTEMPTS = 10;

    private final OrderMediaTransactions transactions;
    private final FileStorage storage;

    public OrderMediaCleanupService(OrderMediaTransactions transactions, FileStorage storage) {
        this.transactions = transactions;
        this.storage = storage;
    }

    public record Result(int removed, int failed) {}

    public Result cleanup(int batchSize) {
        int removed = 0;
        int failed = 0;
        var pending = transactions.deleting(batchSize);
        if (pending.size() < batchSize) {
            for (long id : transactions.expiredCandidates(batchSize - pending.size())) transactions.claimExpired(id);
            pending = transactions.deleting(batchSize);
        }
        for (var row : pending) {
            if (delete(row)) removed++;
            else failed++;
        }
        return new Result(removed, failed);
    }

    public void discard(long memberId, String publicId) {
        OrderMediaAccess.validate(publicId);
        long id = transactions.claimOwnTemp(memberId, publicId).orElseThrow(OrderMediaAccess::missing);
        delete(new OrderMediaCleanupRow(id, publicId, 0));
    }

    private boolean delete(OrderMediaCleanupRow row) {
        try {
            storage.delete(OrderMedia.storageKey(row.publicId()));
        } catch (Exception failure) {
            transactions.recordDeleteFailure(row.id());
            int attempts = row.deleteAttempts() + 1;
            if (attempts >= WARN_ATTEMPTS)
                log.warn(
                        "Order media delete keeps failing id={} attempts={} type={}",
                        row.id(),
                        attempts,
                        failure.getClass().getSimpleName());
            return false;
        }
        return transactions.remove(row.publicId());
    }
}
