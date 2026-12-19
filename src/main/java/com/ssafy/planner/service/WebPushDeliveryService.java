package com.ssafy.planner.service;

import com.ssafy.planner.model.PushDeliveryTarget;
import com.ssafy.planner.repository.NotificationDeliveryRepository;
import com.ssafy.planner.repository.PushSubscriptionRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 웹 푸시 delivery 상태 기록. 각 메서드는 짧은 트랜잭션이고, HTTP 발송은 이 트랜잭션 밖({@link WebPushDispatcher})에서 한다.
 */
@Service
public class WebPushDeliveryService {
    static final String SUBSCRIPTION_GONE = "SUBSCRIPTION_GONE";
    static final String FAILED_PERMANENT = "FAILED_PERMANENT";

    private final NotificationDeliveryRepository deliveries;
    private final PushSubscriptionRepository subscriptions;

    WebPushDeliveryService(NotificationDeliveryRepository deliveries, PushSubscriptionRepository subscriptions) {
        this.deliveries = deliveries;
        this.subscriptions = subscriptions;
    }

    /** 만료된 구독을 정리하고 알림의 delivery를 만든 뒤, 지금 보낼 delivery id를 돌려준다. */
    @Transactional
    public List<Long> enqueue(long notificationId, long userId, Instant now) {
        subscriptions.deleteExpired(userId, now);
        deliveries.enqueue(notificationId, now);
        return deliveries.pendingIds(notificationId);
    }

    @Transactional(readOnly = true)
    public List<Long> dueIds(Instant now, int limit) {
        return deliveries.dueIds(now, limit);
    }

    /** 이 워커가 시도를 가져갔으면 발송 대상, 아니면 빈 값. */
    @Transactional
    public Optional<PushDeliveryTarget> claim(long deliveryId, Instant now, Instant leaseUntil) {
        if (!deliveries.claim(deliveryId, now, leaseUntil)) {
            return Optional.empty();
        }
        return deliveries.findTarget(deliveryId);
    }

    /** 가져간 delivery를 발송 직전에 다시 읽는다. 그 사이 탈퇴로 지워졌으면 빈 값. */
    @Transactional(readOnly = true)
    public Optional<PushDeliveryTarget> reload(long deliveryId) {
        return deliveries.findTarget(deliveryId);
    }

    @Transactional
    public void recordSent(PushDeliveryTarget target, int statusCode, String messageId, Instant now) {
        deliveries.markSent(target.deliveryId(), statusCode, messageId, now);
        if (target.subscriptionId() != null) {
            subscriptions.markSuccess(target.subscriptionId(), now);
        }
    }

    /** 404/410: 구독이 만료·폐기됐다. 기록하고 구독을 지운다(이 구독의 다른 delivery는 push_subscription_id가 NULL이 됨). */
    @Transactional
    public void recordGone(PushDeliveryTarget target, Integer statusCode, Instant now) {
        deliveries.markFinished(target.deliveryId(), SUBSCRIPTION_GONE, statusCode,
                statusCode == null ? SUBSCRIPTION_GONE : "HTTP_" + statusCode, now);
        if (target.subscriptionId() != null) {
            subscriptions.delete(target.subscriptionId());
        }
    }

    @Transactional
    public void recordRetry(PushDeliveryTarget target, Integer statusCode, String errorCode, Instant next, Instant now) {
        deliveries.markRetry(target.deliveryId(), statusCode, errorCode, next, now);
    }

    @Transactional
    public void recordFailed(PushDeliveryTarget target, Integer statusCode, String errorCode, Instant now) {
        deliveries.markFinished(target.deliveryId(), FAILED_PERMANENT, statusCode, errorCode, now);
    }
}
