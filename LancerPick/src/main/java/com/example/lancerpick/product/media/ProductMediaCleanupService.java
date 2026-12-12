package com.example.lancerpick.product.media;

import com.example.lancerpick.common.file.FileStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 미연결·분리·업로드 불명 파일 청소. 한 실행에서 먼저 이전 실행의 DELETING 행을 다시 처리하고, 남은 몫만큼 새 행을 DELETING으로 확정한다.
 * 각 행은 (1) DELETING 확정 → (2) 저장소 삭제(없는 키도 성공) → (3) 행 삭제 순서이며 모든 단계가 반복 실행에 안전하다.
 * (2)가 실패하면 delete_attempts만 늘리고 다음 실행에서 다시 시도한다. (3)이 실패하면 다음 실행에서 (2)가 파일 없음으로 성공하고 (3)을 다시 한다.
 */
@Service
public class ProductMediaCleanupService {
    private static final Logger log = LoggerFactory.getLogger(ProductMediaCleanupService.class);
    static final int WARN_ATTEMPTS = 10;

    private final ProductMediaTransactions transactions;
    private final FileStorage storage;

    public ProductMediaCleanupService(ProductMediaTransactions transactions, FileStorage storage) {
        this.transactions = transactions;
        this.storage = storage;
    }

    public record Result(int removed, int failed) {}

    public Result cleanup(int batchSize) {
        int removed = 0;
        int failed = 0;
        var pending = transactions.deleting(batchSize);
        if (pending.size() < batchSize) {
            transactions.claimExpired(batchSize - pending.size());
            pending = transactions.deleting(batchSize);
        }
        for (var row : pending) {
            try {
                storage.delete(ProductMedia.storageKey(row.publicId()));
            } catch (Exception failure) {
                failed++;
                transactions.recordDeleteFailure(row.id());
                int attempts = row.deleteAttempts() + 1;
                if (attempts >= WARN_ATTEMPTS)
                    log.warn(
                            "Product media delete keeps failing id={} attempts={} type={}",
                            row.id(),
                            attempts,
                            failure.getClass().getSimpleName());
                continue;
            }
            if (transactions.remove(row.id())) removed++;
        }
        return new Result(removed, failed);
    }
}
