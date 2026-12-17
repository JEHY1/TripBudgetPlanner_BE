package com.ssafy.planner.scheduler;
import com.ssafy.planner.service.TripLifecycleService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class TripLifecycleScheduler {
    private final TripLifecycleService lifecycleService;

    TripLifecycleScheduler(TripLifecycleService lifecycleService) {
        this.lifecycleService = lifecycleService;
    }

    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
    void freezePlansAtTripStart() {
        lifecycleService.freezeStartedPlans();
    }
}
