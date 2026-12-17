package com.ssafy.planner.service;

import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptRepository;

import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 영수증 보존 정리(데이터 모델 4.3 Job C). 업로드 뒤 7일 지난 미확정 영수증은 EXPIRED로 바꾸고
 * 이미지와 미확정 OCR 값을 지운다. 확정 영수증은 `image_expires_at`이 지나면 이미지만 지운다.
 * 저장소 삭제에 실패한 건은 표시하지 않고 다음 실행에서 다시 시도한다.
 */
@Service
public class ReceiptRetentionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptRetentionService.class);

    private final ReceiptRepository repository;
    private final ReceiptImageStorage storage;
    private final Clock clock;

    ReceiptRetentionService(ReceiptRepository repository, ReceiptImageStorage storage, Clock clock) {
        this.repository = repository;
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
