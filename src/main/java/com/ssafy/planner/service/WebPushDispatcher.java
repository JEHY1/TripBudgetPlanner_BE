package com.ssafy.planner.service;

import com.ssafy.planner.config.WebPushProperties;
import com.ssafy.planner.external.WebPushSender;
import com.ssafy.planner.model.PushDeliveryTarget;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 인앱 알림을 웹 푸시로 보낸다(계약 6.2, 6.5).
 * <ul>
 *   <li>알림을 만든 트랜잭션이 커밋된 뒤 별도 스레드에서 구독마다 delivery를 만들고 바로 보낸다.
 *       발송 실패는 알림·리포트 트랜잭션에 영향을 주지 않는다.</li>
 *   <li>2xx: SENT. 404/410: SUBSCRIPTION_GONE + 구독 삭제. 429·5xx·네트워크 오류: RETRY_WAIT(백오프,
 *       Retry-After가 더 길면 그 값). 최대 시도 수를 넘거나 TTL이 지나면 FAILED_PERMANENT. 그 밖의 4xx: FAILED_PERMANENT.</li>
 *   <li>재시도는 {@code WebPushRetryScheduler}가 {@link #processDue()}로 처리한다.</li>
 * </ul>
 * 전달은 at-least-once다(발송 직후 기록 전에 프로세스가 죽으면 lease가 지난 뒤 다시 보낼 수 있다).
 * 로그에 endpoint·키를 남기지 않는다.
 */
@Component
public class WebPushDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(WebPushDispatcher.class);
    static final int PAYLOAD_VERSION = 1;

    private final WebPushDeliveryService deliveryService;
    private final PushSubscriptionCrypto crypto;
    private final WebPushSender sender;
    private final WebPushProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "web-push");
        thread.setDaemon(true);
        return thread;
    });

    WebPushDispatcher(
            WebPushDeliveryService deliveryService,
            PushSubscriptionCrypto crypto,
            WebPushSender sender,
            WebPushProperties properties,
            ObjectMapper objectMapper,
            Clock clock) {
        this.deliveryService = deliveryService;
        this.crypto = crypto;
        this.sender = sender;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** 현재 트랜잭션이 커밋되면 발송을 시작한다. 롤백되면 보내지 않는다. 트랜잭션 밖이면 바로 시작한다. */
    public void dispatchAfterCommit(long notificationId, long userId) {
        if (!sender.isReady()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(notificationId, userId);
                }
            });
        } else {
            submit(notificationId, userId);
        }
    }

    private void submit(long notificationId, long userId) {
        try {
            executor.execute(() -> dispatch(notificationId, userId));
        } catch (RuntimeException exception) {
            LOGGER.warn("Web push dispatch for notification {} was not scheduled: {}",
                    notificationId, exception.getClass().getName());
        }
    }

    void dispatch(long notificationId, long userId) {
        try {
            for (long deliveryId : deliveryService.enqueue(notificationId, userId, clock.instant())) {
                attempt(deliveryId);
            }
        } catch (RuntimeException exception) {
            LOGGER.error("Web push dispatch failed for notification {}: {}",
                    notificationId, exception.getClass().getName());
        }
    }

    /** 재시도 차례가 된(또는 lease가 끝난) delivery를 처리한다. 처리한 건수. */
    public int processDue() {
        if (!sender.isReady()) {
            return 0;
        }
        List<Long> due = deliveryService.dueIds(clock.instant(), properties.batchSize());
        for (long deliveryId : due) {
            attempt(deliveryId);
        }
        return due.size();
    }

    void attempt(long deliveryId) {
        Instant now = clock.instant();
        Optional<PushDeliveryTarget> claimed;
        try {
            claimed = deliveryService.claim(deliveryId, now, now.plus(properties.claimLease()));
        } catch (RuntimeException exception) {
            LOGGER.error("Web push delivery {} could not be claimed: {}", deliveryId, exception.getClass().getName());
            return;
        }
        if (claimed.isEmpty()) {
            return;
        }
        PushDeliveryTarget target = claimed.get();
        try {
            send(target, now);
        } catch (RuntimeException exception) {
            LOGGER.error("Web push delivery {} failed: {}", deliveryId, exception.getClass().getName());
            retryOrFail(target, null, "INTERNAL_ERROR", null, clock.instant());
        }
    }

    private void send(PushDeliveryTarget target, Instant now) {
        if (target.subscriptionId() == null) {
            deliveryService.recordGone(target, null, now);
            return;
        }
        Duration remaining = properties.ttl().minus(Duration.between(target.notificationCreatedAt(), now));
        if (remaining.isNegative() || remaining.isZero()) {
            deliveryService.recordFailed(target, null, "EXPIRED", now);
            return;
        }
        WebPushSender.Target destination = new WebPushSender.Target(
                new String(crypto.decrypt(target.endpointEnc()), java.nio.charset.StandardCharsets.UTF_8),
                crypto.decrypt(target.p256dhEnc()),
                crypto.decrypt(target.authEnc()));
        WebPushSender.Result result;
        try {
            result = sender.send(destination, payload(target), remaining);
        } catch (WebPushSender.DeliveryException exception) {
            if (exception.retryable()) {
                retryOrFail(target, null, exception.code(), null, clock.instant());
            } else {
                deliveryService.recordFailed(target, null, exception.code(), clock.instant());
            }
            return;
        }
        Instant finished = clock.instant();
        int status = result.statusCode();
        if (status >= 200 && status < 300) {
            deliveryService.recordSent(target, status, result.messageId(), finished);
        } else if (status == 404 || status == 410) {
            deliveryService.recordGone(target, status, finished);
        } else if (status == 429 || status >= 500) {
            retryOrFail(target, status, "HTTP_" + status, result.retryAfter(), finished);
        } else {
            deliveryService.recordFailed(target, status, status == 413 ? "PAYLOAD_TOO_LARGE" : "HTTP_" + status, finished);
        }
    }

    private void retryOrFail(PushDeliveryTarget target, Integer status, String code, Duration retryAfter, Instant now) {
        int attempts = target.attemptCount();
        if (attempts >= properties.maxAttempts()) {
            deliveryService.recordFailed(target, status, code, now);
            return;
        }
        Duration wait = properties.backoff().get(attempts - 1);
        if (retryAfter != null && retryAfter.compareTo(wait) > 0) {
            wait = retryAfter;
        }
        Instant next = now.plus(wait);
        if (next.isAfter(target.notificationCreatedAt().plus(properties.ttl()))) {
            deliveryService.recordFailed(target, status, code, now);
            return;
        }
        deliveryService.recordRetry(target, status, code, next, now);
    }

    /** 수치·리소스 ID와 서버가 만든 제목·본문만 담는다(계약 6.1). */
    private byte[] payload(PushDeliveryTarget target) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("payloadVersion", PAYLOAD_VERSION);
        message.put("notificationId", Long.toString(target.notificationId()));
        message.put("type", target.type());
        message.put("tripId", target.tripId() == null ? null : Long.toString(target.tripId()));
        message.put("reportId", target.reportId() == null ? null : Long.toString(target.reportId()));
        message.put("title", target.title());
        message.put("body", target.body());
        try {
            return objectMapper.writeValueAsBytes(message);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Push payload could not be serialized.", exception);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
