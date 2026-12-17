package com.ssafy.planner.scheduler;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.service.AttractionSyncService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 02:00 Asia/Seoul에 TourAPI 관광정보를 동기화한다(FR-BAT-01). */
@Component
public class AttractionSyncScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AttractionSyncScheduler.class);

    private final AttractionSyncService syncService;
    private final TourApiProperties properties;

    AttractionSyncScheduler(AttractionSyncService syncService, TourApiProperties properties) {
        this.syncService = syncService;
        this.properties = properties;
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
    }
}
