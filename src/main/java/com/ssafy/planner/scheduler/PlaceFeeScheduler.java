package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.PlaceFeeService;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 입장료 안내 미리 받기(결정 D47). 그날 사용자가 쓰고 남은 몫만 쓰도록 하루가 끝날 때 돈다. */
@Component
public class PlaceFeeScheduler {
    private final PlaceFeeService service;

    PlaceFeeScheduler(PlaceFeeService service) {
        this.service = service;
    }

    @Scheduled(cron = "0 30 23 * * *", zone = "Asia/Seoul")
    void collectDaily() {
        Thread.ofPlatform().name("place-fee-collect").daemon().start(service::collect);
    }
}
