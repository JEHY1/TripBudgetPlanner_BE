package com.ssafy.planner.scheduler;

import com.ssafy.planner.service.WebPushDispatcher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 웹 푸시 재시도(RETRY_WAIT)와 lease가 끝난 PENDING delivery를 주기적으로 보낸다. */
@Component
public class WebPushRetryScheduler {
    private static final Logger LOGGER = LoggerFactory.getLogger(WebPushRetryScheduler.class);

    private final WebPushDispatcher dispatcher;
    private final boolean enabled;

    WebPushRetryScheduler(
            WebPushDispatcher dispatcher,
            @Value("${ssafy.web-push.retry-scheduler-enabled:true}") boolean enabled) {
        this.dispatcher = dispatcher;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${ssafy.web-push.retry-poll-ms:60000}",
            initialDelayString = "${ssafy.web-push.retry-poll-ms:60000}")
    void retryDue() {
        if (!enabled) {
            return;
        }
        try {
            int processed = dispatcher.processDue();
            if (processed > 0) {
                LOGGER.info("Web push retry processed {} deliveries", processed);
            }
        } catch (RuntimeException exception) {
            LOGGER.error("Web push retry failed: {}", exception.getClass().getName());
        }
    }
}
