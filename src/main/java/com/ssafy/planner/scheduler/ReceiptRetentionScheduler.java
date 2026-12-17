package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.ReceiptRetentionService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 03:40 Asia/Seoul에 영수증 이미지 보존 기한을 정리한다. */
@Component
public class ReceiptRetentionScheduler {
    private final ReceiptRetentionService retentionService;

    ReceiptRetentionScheduler(ReceiptRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(cron = "0 40 3 * * *", zone = "Asia/Seoul")
    void purgeReceiptImages() {
        retentionService.purge();
    }
}
