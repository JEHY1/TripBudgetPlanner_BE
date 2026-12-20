package com.ssafy.planner.scheduler;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.repository.DailyCallCounterRepository;
import com.ssafy.planner.service.AttractionSyncService;
import com.ssafy.planner.service.FestivalPeriodSyncService;

import java.time.Clock;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 02:00 Asia/Seoul에 TourAPI 관광정보를 동기화한다(FR-BAT-01). */
@Component
public class AttractionSyncScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionSyncScheduler.class);

    private final AttractionSyncService syncService;
    private final FestivalPeriodSyncService festivalService;
    private final DailyCallCounterRepository counters;
    private final TourApiProperties properties;
    private final Clock clock;

    AttractionSyncScheduler(
            AttractionSyncService syncService,
            FestivalPeriodSyncService festivalService,
            DailyCallCounterRepository counters,
            TourApiProperties properties,
            Clock clock) {
        this.syncService = syncService;
        this.festivalService = festivalService;
        this.counters = counters;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "Asia/Seoul")
    void syncAttractions() {
        if (!properties.isSyncEnabled()) {
            LOGGER.info("Attraction sync schedule is disabled (TOUR_API_SYNC_ENABLED=false)");
            return;
        }
        try {
            syncService.syncAll();
        } catch (RuntimeException exception) {
            LOGGER.error("Attraction sync failed: {}", exception.getClass().getName());
        }
        try {
            // 새로 적재된 축제에도 기간을 채우도록 관광지 동기화 뒤에 한다
            festivalService.sync();
            counters.deleteBefore(LocalDate.now(clock).minusDays(30));
        } catch (RuntimeException exception) {
            LOGGER.error("Festival period sync failed: {}", exception.getClass().getName());
        }
    }
}
