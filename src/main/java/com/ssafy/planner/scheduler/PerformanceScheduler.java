package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.PerformanceSyncService;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 공연 수집(결정 D46). 몇 분 걸리므로 정기 작업이 함께 쓰는 스레드가 아니라 자기 스레드에서 돈다. */
@Component
public class PerformanceScheduler {
    private final PerformanceSyncService syncService;

    PerformanceScheduler(PerformanceSyncService syncService) {
        this.syncService = syncService;
    }

    /** 처음 켰거나 수집 중에 서버가 다시 떴으면 이어 받는다. 기동을 막지 않는다. */
    @EventListener(ApplicationReadyEvent.class)
    void resumeOnStartup() {
        start(syncService::resume);
    }

    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Seoul")
    void syncDaily() {
        start(syncService::sync);
    }

    /** 새벽 실행이 장애로 끝나지 못했으면 낮에 이어 받는다. 남은 것이 없으면 외부를 부르지 않는다. */
    @Scheduled(cron = "0 0 9,13,17 * * *", zone = "Asia/Seoul")
    void resumeUnfinished() {
        start(syncService::resume);
    }

    private static void start(Runnable work) {
        Thread.ofPlatform().name("performance-sync").daemon().start(work);
    }
}
