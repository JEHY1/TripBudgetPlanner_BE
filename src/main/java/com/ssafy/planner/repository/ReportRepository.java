package com.ssafy.planner.repository;

import com.ssafy.planner.model.ReportRecord;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 리포트 집계용 소비 합계와 저장 리포트(`reports`). 집계는 소프트 삭제 소비를 제외한다. */
@Repository
public class ReportRepository {
    private static final RowMapper<ReportRecord> REPORT_MAPPER = (rs, row) -> new ReportRecord(
            rs.getLong("id"),
            rs.getLong("trip_id"),
            rs.getString("kind"),
            rs.getObject("report_date", LocalDate.class),
            rs.getLong("source_version"),
            rs.getString("numeric_snapshot"),
            rs.getTimestamp("generated_at").toInstant());

    private final JdbcTemplate jdbcTemplate;

    ReportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 유형별 합계. `spentOn`이 null이면 전체, 아니면 그 날짜만. */
    public List<Total> categoryTotals(long tripId, LocalDate spentOn) {
        List<Object> args = new ArrayList<>();
        args.add(tripId);
        String dateCondition = "";
        if (spentOn != null) {
            dateCondition = " AND spent_on = ?";
            args.add(Date.valueOf(spentOn));
        }
        return jdbcTemplate.query(
                "SELECT category AS group_key, SUM(amount) AS amount, COUNT(*) AS cnt FROM expenses"
                        + " WHERE trip_id = ? AND deleted_at IS NULL" + dateCondition + " GROUP BY category",
                (rs, row) -> total(rs, null),
                args.toArray());
    }

    /** 장소별(제거된 장소 포함, 스냅샷 이름) 합계와 장소 없는 소비의 공통 비용 유형별 합계. */
    public List<PlaceTotal> placeTotals(long tripId) {
        return jdbcTemplate.query(
                """
                SELECT e.trip_place_id,
                       CASE WHEN e.trip_place_id IS NOT NULL THEN NULL
                            WHEN e.category = 'lodging' THEN 'lodging'
                            WHEN e.category = 'transport' THEN 'transport'
                            ELSE 'etc' END AS cost_type,
                       MAX(p.name) AS name,
                       SUM(e.amount) AS amount,
                       COUNT(*) AS cnt
                FROM expenses e
                LEFT JOIN trip_places p ON p.trip_id = e.trip_id AND p.id = e.trip_place_id
                WHERE e.trip_id = ? AND e.deleted_at IS NULL
                GROUP BY e.trip_place_id, cost_type
                """,
                (rs, row) -> {
                    long placeId = rs.getLong("trip_place_id");
                    return new PlaceTotal(
                            rs.wasNull() ? null : placeId,
                            rs.getString("cost_type"),
                            rs.getString("name"),
                            rs.getLong("amount"),
                            rs.getLong("cnt"));
                },
                tripId);
    }

    /** 날짜별 합계. */
    public List<DayTotal> dayTotals(long tripId) {
        return jdbcTemplate.query(
                """
                SELECT spent_on, SUM(amount) AS amount, COUNT(*) AS cnt FROM expenses
                WHERE trip_id = ? AND deleted_at IS NULL
                GROUP BY spent_on
                """,
                (rs, row) -> new DayTotal(
                        rs.getObject("spent_on", LocalDate.class), rs.getLong("amount"), rs.getLong("cnt")),
                tripId);
    }

    /** `date`보다 앞선 날짜의 소비 합계. 여행 시작 전 소비도 포함한다. */
    public long spentBefore(long tripId, LocalDate date) {
        Long amount = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM expenses"
                        + " WHERE trip_id = ? AND deleted_at IS NULL AND spent_on < ?",
                Long.class,
                tripId,
                Date.valueOf(date));
        return amount == null ? 0 : amount;
    }

    public Optional<ReportRecord> findLatest(long tripId, String kind, LocalDate reportDate) {
        return jdbcTemplate.query(
                        """
                        SELECT id, trip_id, kind, report_date, source_version, numeric_snapshot, generated_at
                        FROM reports WHERE trip_id = ? AND kind = ? AND report_date = ?
                        ORDER BY id DESC LIMIT 1
                        """,
                        REPORT_MAPPER,
                        tripId,
                        kind,
                        Date.valueOf(reportDate))
                .stream()
                .findFirst();
    }

    public List<ReportRecord> list(long tripId, String kind, int page, int size) {
        List<Object> args = new ArrayList<>();
        args.add(tripId);
        String kindCondition = "";
        if (kind != null) {
            kindCondition = " AND kind = ?";
            args.add(kind);
        }
        args.add(size);
        args.add((long) page * size);
        return jdbcTemplate.query(
                "SELECT id, trip_id, kind, report_date, source_version, numeric_snapshot, generated_at FROM reports"
                        + " WHERE trip_id = ?" + kindCondition + " ORDER BY report_date DESC, id DESC LIMIT ? OFFSET ?",
                REPORT_MAPPER,
                args.toArray());
    }

    /** 저장된 리포트의 내용을 바꾼다. id는 그대로다. */
    public void update(
            long id,
            LocalDate reportDate,
            long sourceVersion,
            String numericSnapshot,
            Instant generatedAt) {
        jdbcTemplate.update(
                """
                UPDATE reports
                SET report_date = ?, source_version = ?, numeric_snapshot = ?, generated_at = ?
                WHERE id = ?
                """,
                Date.valueOf(reportDate),
                sourceVersion,
                numericSnapshot,
                Timestamp.from(generatedAt),
                id);
    }

    public long count(long tripId, String kind) {
        Long count = kind == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reports WHERE trip_id = ?", Long.class, tripId)
                : jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM reports WHERE trip_id = ? AND kind = ?", Long.class, tripId, kind);
        return count == null ? 0 : count;
    }

    public long insert(
            long tripId,
            String kind,
            LocalDate reportDate,
            long sourceVersion,
            String numericSnapshot,
            Instant generatedAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO reports (trip_id, kind, report_date, source_version, numeric_snapshot, generated_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, tripId);
            statement.setString(2, kind);
            statement.setDate(3, Date.valueOf(reportDate));
            statement.setLong(4, sourceVersion);
            statement.setString(5, numericSnapshot);
            statement.setTimestamp(6, Timestamp.from(generatedAt));
            return statement;
        }, keyHolder);
        return Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Report insert returned no id."))
                .longValue();
    }

    /** 23:00 일일 리포트 대상: 삭제·완료되지 않았고 기준일이 현재 여행 기간 안인 여행. */
    public List<Long> findDailyReportTargets(LocalDate reportDate) {
        return jdbcTemplate.query(
                """
                SELECT id FROM trips
                WHERE deleted_at IS NULL AND completed_at IS NULL AND start_date <= ? AND end_date >= ?
                ORDER BY id
                """,
                (rs, row) -> rs.getLong("id"),
                Date.valueOf(reportDate),
                Date.valueOf(reportDate));
    }

    private static Total total(ResultSet rs, String ignored) throws SQLException {
        return new Total(rs.getString("group_key"), rs.getLong("amount"), rs.getLong("cnt"));
    }

    public record Total(String key, long amount, long count) {
    }

    public record PlaceTotal(Long tripPlaceId, String commonCostType, String name, long amount, long count) {
    }

    public record DayTotal(LocalDate date, long amount, long count) {
    }
}
