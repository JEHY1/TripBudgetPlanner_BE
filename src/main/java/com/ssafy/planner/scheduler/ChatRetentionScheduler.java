package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.ChatRetentionService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 매일 04:10 Asia/Seoul에 보관 기간이 지난 챗봇 대화를 지운다. */
@Component
public class ChatRetentionScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatRetentionScheduler.class);

    private final ChatRetentionService retentionService;

    ChatRetentionScheduler(ChatRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @Scheduled(cron = "0 10 4 * * *", zone = "Asia/Seoul")
    void purge() {
        try {
            retentionService.purge();
        } catch (RuntimeException exception) {
            LOGGER.error("Chat retention failed: {}", exception.getClass().getName());
        }
    }
}
