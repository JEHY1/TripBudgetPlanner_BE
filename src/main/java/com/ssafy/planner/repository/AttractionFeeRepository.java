package com.ssafy.planner.repository;

import com.ssafy.planner.model.AttractionFeeRecord;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 관광지, 문화시설, 축제의 입장료 안내(결정 D47). */
@Repository
public class AttractionFeeRepository {
    private static final String SELECT =
            "SELECT a.id, a.external_content_id, a.external_content_type, a.event_start_date, a.event_end_date,"
                    + " a.is_active, f.fee_text, f.checked_at"
                    + " FROM attractions a LEFT JOIN attraction_fees f ON f.attraction_id = a.id";
    private static final RowMapper<AttractionFeeRecord> MAPPER = (rs, row) -> {
        Timestamp checkedAt = rs.getTimestamp("checked_at");
        return new AttractionFeeRecord(
                rs.getLong("id"),
                rs.getString("external_content_id"),
                rs.getString("external_content_type"),
                rs.getObject("event_start_date", LocalDate.class),
                rs.getObject("event_end_date", LocalDate.class),
                rs.getBoolean("is_active"),
                rs.getString("fee_text"),
                checkedAt == null ? null : checkedAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;

    AttractionFeeRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<AttractionFeeRecord> find(long attractionId) {
        return findAll(List.of(attractionId)).stream().findFirst();
    }

    public List<AttractionFeeRecord> findAll(Collection<Long> attractionIds) {
        if (attractionIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(", ", Collections.nCopies(attractionIds.size(), "?"));
        return jdbcTemplate.query(SELECT + " WHERE a.id IN (" + marks + ")", MAPPER, attractionIds.toArray());
    }

    public void save(long attractionId, String feeText, Instant checkedAt) {
        jdbcTemplate.update(
                """
                INSERT INTO attraction_fees (attraction_id, fee_text, checked_at) VALUES (?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE fee_text = new.fee_text, checked_at = new.checked_at
                """,
                attractionId, feeText, Timestamp.from(checkedAt));
    }

    /**
     * 끝나지 않은 여행에 담긴 장소 중 안내를 새로 받을 것. 시작이 이른 여행부터다.
     * 여행 기간과 겹치지 않는 축제는 뺀다.
     */
    public List<AttractionFeeRecord> findDueInOpenTrips(
            LocalDate today, Instant textCheckedBefore, Instant emptyCheckedBefore, int limit) {
        return jdbcTemplate.query(
                SELECT + """
                         JOIN (
                            SELECT p.attraction_id, MIN(t.start_date) AS trip_start
                            FROM trips t
                            JOIN trip_places p ON p.trip_id = t.id AND p.removed_at IS NULL
                            JOIN attractions s ON s.id = p.attraction_id
                            WHERE t.deleted_at IS NULL AND t.completed_at IS NULL AND t.end_date >= ?
                              AND (s.external_content_type <> '15'
                                   OR s.event_start_date IS NULL OR s.event_end_date IS NULL
                                   OR (s.event_end_date >= GREATEST(t.start_date, ?)
                                       AND s.event_start_date <= t.end_date))
                            GROUP BY p.attraction_id
                        ) saved ON saved.attraction_id = a.id
                        WHERE a.is_active = TRUE AND a.external_content_type IN ('12', '14', '15')
                          AND (f.checked_at IS NULL
                               OR f.checked_at < CASE WHEN f.fee_text IS NULL THEN ? ELSE ? END)
                        ORDER BY f.checked_at IS NOT NULL, saved.trip_start, a.id
                        LIMIT ?
                        """,
                MAPPER, Date.valueOf(today), Date.valueOf(today),
                Timestamp.from(emptyCheckedBefore), Timestamp.from(textCheckedBefore), limit);
    }
}
