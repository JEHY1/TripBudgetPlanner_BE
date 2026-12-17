package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.DailyReportService;

import java.time.Clock;
import java.time.LocalDate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 23:00 Asia/Seoul에 그날의 일일 리포트를 만든다. */
@Component
public class DailyReportScheduler {
    private final DailyReportService dailyReportService;
    private final Clock clock;

    DailyReportScheduler(DailyReportService dailyReportService, Clock clock) {
        this.dailyReportService = dailyReportService;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0 23 * * *", zone = "Asia/Seoul")
    void generateDailyReports() {
        dailyReportService.generate(LocalDate.now(clock));
    }
}
