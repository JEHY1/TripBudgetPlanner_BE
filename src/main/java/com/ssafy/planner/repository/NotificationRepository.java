package com.ssafy.planner.repository;

import com.ssafy.planner.model.NotificationPreferenceRecord;
import com.ssafy.planner.model.NotificationRecord;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 인앱 알림과 사용자 알림 설정. `dedupe_key` unique가 최종 중복 방지자다. */
@Repository
public class NotificationRepository {
    private static final String COLUMNS =
            "id, user_id, trip_id, report_id, type, dedupe_key, title, body, payload_version, payload, "
                    + "created_at, read_at";

    private static final RowMapper<NotificationRecord> MAPPER = (rs, row) -> new NotificationRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            nullableLong(rs, "trip_id"),
            nullableLong(rs, "report_id"),
            rs.getString("type"),
            rs.getString("dedupe_key"),
            rs.getString("title"),
            rs.getString("body"),
            rs.getInt("payload_version"),
            rs.getString("payload"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant());

    private final JdbcTemplate jdbcTemplate;

    NotificationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** `createdAt DESC, id DESC`. 커서가 있으면 그 항목 다음부터. */
    public List<NotificationRecord> feed(long userId, boolean unreadOnly, Cursor after, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM notifications WHERE user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (unreadOnly) {
            sql.append(" AND read_at IS NULL");
        }
        if (after != null) {
            sql.append(" AND (created_at < ? OR (created_at = ? AND id < ?))");
            Timestamp createdAt = Timestamp.from(after.createdAt());
            args.add(createdAt);
            args.add(createdAt);
            args.add(after.id());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(limit);
        return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
    }

    public long countUnread(long userId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND read_at IS NULL", Long.class, userId);
        return count == null ? 0 : count;
    }

    public Optional<NotificationRecord> find(long userId, long notificationId) {
        return jdbcTemplate.query(
                        "SELECT " + COLUMNS + " FROM notifications WHERE user_id = ? AND id = ?",
                        MAPPER,
                        userId,
                        notificationId)
                .stream()
                .findFirst();
    }

    public void markRead(long userId, long notificationId, Instant now) {
        jdbcTemplate.update(
                "UPDATE notifications SET read_at = ? WHERE user_id = ? AND id = ? AND read_at IS NULL",
                Timestamp.from(now),
                userId,
                notificationId);
    }

    /** 같은 dedupe key가 이미 있으면 만들지 않고 false. */
    public boolean insertIfAbsent(
            long userId,
            long tripId,
            Long reportId,
            String type,
            String dedupeKey,
            String title,
            String body,
            String payload,
            Instant createdAt) {
        try {
            return jdbcTemplate.update(
                    """
                    INSERT INTO notifications
                        (user_id, trip_id, report_id, type, dedupe_key, title, body, payload_version, payload, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                    """,
                    userId,
                    tripId,
                    reportId,
                    type,
                    dedupeKey,
                    title,
                    body,
                    payload,
                    Timestamp.from(createdAt)) == 1;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    public Optional<NotificationPreferenceRecord> findPreferences(long userId) {
        return jdbcTemplate.query(
                        """
                        SELECT daily_report_in_app_enabled, budget_80_enabled, budget_exceeded_enabled,
                               daily_target_exceeded_enabled, time_zone
                        FROM notification_preferences WHERE user_id = ?
                        """,
                        (rs, row) -> new NotificationPreferenceRecord(
                                rs.getBoolean("daily_report_in_app_enabled"),
                                rs.getBoolean("budget_80_enabled"),
                                rs.getBoolean("budget_exceeded_enabled"),
                                rs.getBoolean("daily_target_exceeded_enabled"),
                                rs.getString("time_zone")),
                        userId)
                .stream()
                .findFirst();
    }

    public void savePreferences(long userId, NotificationPreferenceRecord preferences, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO notification_preferences
                    (user_id, daily_report_in_app_enabled, budget_80_enabled, budget_exceeded_enabled,
                     daily_target_exceeded_enabled, time_zone, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    daily_report_in_app_enabled = VALUES(daily_report_in_app_enabled),
                    budget_80_enabled = VALUES(budget_80_enabled),
                    budget_exceeded_enabled = VALUES(budget_exceeded_enabled),
                    daily_target_exceeded_enabled = VALUES(daily_target_exceeded_enabled),
                    time_zone = VALUES(time_zone),
                    updated_at = VALUES(updated_at)
                """,
                userId,
                preferences.dailyReportInAppEnabled(),
                preferences.budget80Enabled(),
                preferences.budgetExceededEnabled(),
                preferences.dailyTargetExceededEnabled(),
                preferences.timeZone(),
                Timestamp.from(now));
    }

    /** 전체 예산 값이 바뀔 때만 오르는 버전(예산 알림 dedupe용). */
    public long budgetVersion(long tripId) {
        Long version = jdbcTemplate.queryForObject(
                "SELECT budget_version FROM trips WHERE id = ?", Long.class, tripId);
        return version == null ? 0 : version;
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    /** 피드 커서 위치. */
    public record Cursor(Instant createdAt, long id) {
    }
}
