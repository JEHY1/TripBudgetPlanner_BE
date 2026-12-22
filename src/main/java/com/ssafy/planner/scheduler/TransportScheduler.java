package com.ssafy.planner.scheduler;

import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.repository.TransportFareCacheRepository;
import com.ssafy.planner.service.TransportNodeSyncService;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 터미널·역 목록 갱신과 오래된 운임 정리(결정 D44). 기능이 꺼져 있으면 외부를 부르지 않는다. */
@Component
public class TransportScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TransportScheduler.class);
    private static final Duration KEEP_FARES = Duration.ofDays(14);

    private final TransportNodeSyncService syncService;
    private final TransportFareCacheRepository fares;
    private final DailyCallCounterRepository counters;
    private final Clock clock;

    TransportScheduler(
            TransportNodeSyncService syncService,
            TransportFareCacheRepository fares,
            DailyCallCounterRepository counters,
            Clock clock) {
        this.syncService = syncService;
        this.fares = fares;
        this.counters = counters;
        this.clock = clock;
    }

    /** 처음 켠 서버에서 목록을 채운다. 기동을 막지 않는다. */
    @EventListener(ApplicationReadyEvent.class)
    void loadMissingNodes() {
        Thread.ofPlatform().name("transport-node-load").daemon().start(syncService::syncMissing);
    }

    @Scheduled(cron = "0 30 5 * * MON", zone = "Asia/Seoul")
    void syncNodes() {
        syncService.syncAll();
    }

    /** 관광지 동기화를 꺼도 호출 수 기록이 쌓이지 않게 여기서도 30일 지난 것을 지운다. */
    @Scheduled(cron = "0 20 5 * * *", zone = "Asia/Seoul")
    void cleanUp() {
        int deleted = fares.deleteFetchedBefore(clock.instant().minus(KEEP_FARES));
        counters.deleteBefore(LocalDate.now(clock).minusDays(30));
        LOGGER.info("Transport fare cleanup finished: deleted={}", deleted);
    }
}
