package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.ReceiptRetentionService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 03:40 Asia/Seoul에 영수증 이미지 보존 기한을 정리하고, 탈퇴한 회원의 이미지는 1분마다 지운다. */
@Component
public class ReceiptRetentionScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptRetentionScheduler.class);

    private final ReceiptRetentionService retentionService;

    ReceiptRetentionScheduler(ReceiptRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(cron = "0 40 3 * * *", zone = "Asia/Seoul")
    void purgeReceiptImages() {
        retentionService.purge();
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void purgeQueuedImages() {
        try {
            retentionService.purgeQueuedImages();
        } catch (RuntimeException exception) {
            LOGGER.error("Queued receipt image deletion failed: {}", exception.getClass().getName());
        }
    }
}
