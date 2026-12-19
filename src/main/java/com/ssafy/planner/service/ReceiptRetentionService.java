package com.ssafy.planner.service;

import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptImageDeletionRepository;
import com.ssafy.planner.repository.ReceiptImageDeletionRepository.PendingDeletion;
import com.ssafy.planner.repository.ReceiptRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 영수증 보존 정리(데이터 모델 4.3 Job C). 업로드 뒤 7일 지난 미확정 영수증은 EXPIRED로 바꾸고
 * 이미지와 미확정 OCR 값을 지운다. 확정 영수증은 `image_expires_at`이 지나면 이미지만 지운다.
 * 저장소 삭제에 실패한 건은 표시하지 않고 다음 실행에서 다시 시도한다.
 * 회원 탈퇴로 DB 행이 이미 없는 이미지는 삭제 대기열로 지운다(결정 D38).
 */
@Service
public class ReceiptRetentionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptRetentionService.class);

    private static final int DELETION_BATCH_SIZE = 100;
    /** 저장소 장애 때 한 실행이 오래 걸려 다른 정기 작업을 막지 않게 멈추는 연속 실패 수. */
    private static final int MAX_CONSECUTIVE_FAILURES = 3;
    private static final Duration MAX_DELETION_BACKOFF = Duration.ofHours(1);

    private final ReceiptRepository repository;
    private final ReceiptImageDeletionRepository deletions;
    private final ReceiptImageStorage storage;
    private final Clock clock;

    ReceiptRetentionService(
            ReceiptRepository repository,
            ReceiptImageDeletionRepository deletions,
            ReceiptImageStorage storage,
            Clock clock) {
        this.repository = repository;
        this.deletions = deletions;
        this.storage = storage;
        this.clock = clock;
    }

    public void purge() {
        Instant now = clock.instant();
        for (Long receiptId : repository.findExpiredUnconfirmed(now.minus(ReceiptService.UNCONFIRMED_RETENTION))) {
            ReceiptRecord receipt = repository.findById(receiptId).orElse(null);
            if (receipt != null && deleteImage(receipt)) {
                repository.closeUnconfirmed(receiptId, "EXPIRED", now);
            }
        }
        for (Long receiptId : repository.findImagesPastExpiry(now)) {
            ReceiptRecord receipt = repository.findById(receiptId).orElse(null);
            if (receipt != null && deleteImage(receipt)) {
                repository.markImageDeleted(receiptId, now);
            }
        }
    }

    /**
     * 탈퇴한 회원의 영수증 이미지를 저장소에서 지운다. 실패하면 1분부터 두 배씩, 최대 1시간 간격으로 성공할 때까지 다시 한다.
     * 이미 없는 이미지는 성공이므로 저장소에서 지운 직후 서버가 꺼져도 다음 실행이 이어서 정리한다.
     */
    public void purgeQueuedImages() {
        int consecutiveFailures = 0;
        for (PendingDeletion deletion : deletions.due(clock.instant(), DELETION_BATCH_SIZE)) {
            try {
                storage.delete(deletion.storageKey());
            } catch (RuntimeException exception) {
                LOGGER.warn("Queued receipt image deletion {} failed (attempt {}): {}",
                        deletion.id(), deletion.attemptCount() + 1, exception.getClass().getName());
                Duration backoff = Duration.ofMinutes(1L << Math.min(deletion.attemptCount(), 6));
                deletions.postpone(deletion.id(), clock.instant().plus(
                        backoff.compareTo(MAX_DELETION_BACKOFF) > 0 ? MAX_DELETION_BACKOFF : backoff));
                if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                    return;
                }
                continue;
            }
            consecutiveFailures = 0;
            deletions.remove(deletion.id());
        }
    }

    private boolean deleteImage(ReceiptRecord receipt) {
        try {
            storage.delete(receipt.storageKey());
            return true;
        } catch (RuntimeException exception) {
            LOGGER.warn("Receipt image deletion failed for receipt {}: {}", receipt.id(), exception.getClass().getName());
            return false;
        }
    }
}
