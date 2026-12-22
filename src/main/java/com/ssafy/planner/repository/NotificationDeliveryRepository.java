package com.ssafy.planner.repository;

import com.ssafy.planner.model.PushDeliveryTarget;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 알림 x 구독별 WEB_PUSH 전달 이력(계약 6.5).
 * 발송 차례는 `status IN (PENDING, RETRY_WAIT) AND next_attempt_at <= now`이고,
 * 조건부 UPDATE(claim)로 한 시도를 한 워커만 가져간다. claim은 `next_attempt_at`을 lease만큼 미룬다.
 */
@Repository
public class NotificationDeliveryRepository {
    private final JdbcTemplate jdbcTemplate;

    NotificationDeliveryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 알림 소유자가 웹 푸시를 켰으면 만료되지 않은 구독마다 PENDING delivery를 만든다.
     * `(notification_id, push_subscription_id)` unique라 반복 호출해도 한 번만 만든다. 새로 만든 행 수.
     */
    public int enqueue(long notificationId, Instant now) {
        Timestamp at = Timestamp.from(now);
        return jdbcTemplate.update(
                """
                INSERT INTO notification_deliveries
                    (notification_id, push_subscription_id, channel, status, attempt_count, next_attempt_at,
                     created_at, updated_at)
                SELECT n.id, s.id, 'WEB_PUSH', 'PENDING', 0, ?, ?, ?
                FROM notifications n
                JOIN notification_preferences p ON p.user_id = n.user_id AND p.web_push_enabled = TRUE
                JOIN push_subscriptions s ON s.user_id = n.user_id
                    AND (s.expires_at IS NULL OR s.expires_at > ?)
                WHERE n.id = ?
                ON DUPLICATE KEY UPDATE id = notification_deliveries.id
                """,
                at, at, at, at, notificationId);
    }

    public List<Long> pendingIds(long notificationId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM notification_deliveries WHERE notification_id = ? AND status = 'PENDING' ORDER BY id",
                Long.class,
                notificationId);
    }

    public List<Long> dueIds(Instant now, int limit) {
        return jdbcTemplate.queryForList(
                """
                SELECT id FROM notification_deliveries
                WHERE status IN ('PENDING', 'RETRY_WAIT') AND next_attempt_at <= ?
                ORDER BY next_attempt_at, id
                LIMIT ?
                """,
                Long.class,
                Timestamp.from(now),
                limit);
    }

    /** 차례가 된 delivery를 가져간다. 시도 수를 올리고 lease 동안 다른 워커가 못 가져가게 한다. */
    public boolean claim(long id, Instant now, Instant leaseUntil) {
        return jdbcTemplate.update(
                """
                UPDATE notification_deliveries
                SET attempt_count = attempt_count + 1, next_attempt_at = ?, updated_at = ?
                WHERE id = ? AND status IN ('PENDING', 'RETRY_WAIT') AND next_attempt_at <= ?
                """,
                Timestamp.from(leaseUntil),
                Timestamp.from(now),
                id,
                Timestamp.from(now)) == 1;
    }

    public Optional<PushDeliveryTarget> findTarget(long id) {
        return jdbcTemplate.query(
                        """
                        SELECT d.id, n.user_id, d.attempt_count, d.push_subscription_id,
                               s.endpoint_enc, s.p256dh_enc, s.auth_enc,
                               n.id AS notification_id, n.type, n.trip_id, n.report_id, n.title, n.body,
                               n.created_at AS notification_created_at,
                               CASE WHEN n.type = 'TRIP_INVITATION'
                                    THEN JSON_UNQUOTE(JSON_EXTRACT(n.payload, '$.invitationId')) END AS invitation_id
                        FROM notification_deliveries d
                        JOIN notifications n ON n.id = d.notification_id
                        LEFT JOIN push_subscriptions s ON s.id = d.push_subscription_id
                        WHERE d.id = ?
                        """,
                        (rs, row) -> new PushDeliveryTarget(
                                rs.getLong("id"),
                                rs.getLong("user_id"),
                                rs.getInt("attempt_count"),
                                nullableLong(rs, "push_subscription_id"),
                                rs.getBytes("endpoint_enc"),
                                rs.getBytes("p256dh_enc"),
                                rs.getBytes("auth_enc"),
                                rs.getLong("notification_id"),
                                rs.getString("type"),
                                nullableLong(rs, "trip_id"),
                                nullableLong(rs, "report_id"),
                                rs.getString("title"),
                                rs.getString("body"),
                                rs.getTimestamp("notification_created_at").toInstant(),
                                rs.getString("invitation_id")),
                        id)
                .stream()
                .findFirst();
    }

    public void markSent(long id, int statusCode, String messageId, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE notification_deliveries
                SET status = 'SENT', next_attempt_at = NULL, last_status_code = ?, last_error_code = NULL,
                    provider_message_id = ?, sent_at = ?, updated_at = ?
                WHERE id = ?
                """,
                statusCode, messageId, Timestamp.from(now), Timestamp.from(now), id);
    }

    public void markRetry(long id, Integer statusCode, String errorCode, Instant nextAttemptAt, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE notification_deliveries
                SET status = 'RETRY_WAIT', next_attempt_at = ?, last_status_code = ?, last_error_code = ?,
                    updated_at = ?
                WHERE id = ?
                """,
                Timestamp.from(nextAttemptAt), statusCode, errorCode, Timestamp.from(now), id);
    }

    /** 끝난 상태(FAILED_PERMANENT, SUBSCRIPTION_GONE)로 기록한다. */
    public void markFinished(long id, String status, Integer statusCode, String errorCode, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE notification_deliveries
                SET status = ?, next_attempt_at = NULL, last_status_code = ?, last_error_code = ?, updated_at = ?
                WHERE id = ?
                """,
                status, statusCode, errorCode, Timestamp.from(now), id);
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }
}
