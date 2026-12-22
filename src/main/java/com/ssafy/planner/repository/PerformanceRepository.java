package com.ssafy.planner.repository;

import com.ssafy.planner.model.PerformanceRecord;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 공연과 목록 수집 상태(결정 D46). */
@Repository
public class PerformanceRepository {
    private static final String COLUMNS =
            "id, external_id, name, venue_name, region_id, sigungu_name, genre_name, start_date, end_date, price_text,"
                    + " price_state, sort_amount, link_url, detail_checked_at, missing_since";
    private static final RowMapper<PerformanceRecord> MAPPER = (rs, row) -> new PerformanceRecord(
            rs.getLong("id"),
            rs.getString("external_id"),
            rs.getString("name"),
            rs.getString("venue_name"),
            nullableLong(rs, "region_id"),
            rs.getString("sigungu_name"),
            rs.getString("genre_name"),
            rs.getObject("start_date", LocalDate.class),
            rs.getObject("end_date", LocalDate.class),
            rs.getString("price_text"),
            rs.getString("price_state"),
            nullableLong(rs, "sort_amount"),
            rs.getString("link_url"),
            instant(rs, "detail_checked_at"),
            instant(rs, "missing_since"));

    private final JdbcTemplate jdbcTemplate;

    PerformanceRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 목록에서 온 값. 요금 안내는 건드리지 않는다. */
    public record Listed(
            String externalId, String name, String venueName, Long regionId, String sigunguName, String genreName,
            LocalDate startDate, LocalDate endDate) {
    }

    /** 검색 조건. {@code confirmedAfter}보다 먼저 목록에서 빠진 공연은 뺀다. */
    public record Search(LocalDate from, LocalDate to, Long regionId, String keyword, Instant confirmedAfter) {
    }

    public record Counts(long total, long unknown, long unchecked) {
    }

    public record SyncState(Instant listCompletedAt, LocalDate collectedThrough) {
    }

    public Counts count(Search search) {
        List<Object> arguments = new ArrayList<>();
        String where = where(search, arguments);
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) AS total, COALESCE(SUM(price_state = 'UNKNOWN'), 0) AS unknown_count,"
                        + " COALESCE(SUM(price_state IS NULL), 0) AS unchecked_count FROM performances" + where,
                (rs, row) -> new Counts(
                        rs.getLong("total"), rs.getLong("unknown_count"), rs.getLong("unchecked_count")),
                arguments.toArray());
    }

    /** 금액이 적은 순, 읽지 못함, 아직 안 받음 순서다. */
    public List<PerformanceRecord> search(Search search, int page, int size) {
        List<Object> arguments = new ArrayList<>();
        String where = where(search, arguments);
        arguments.add(size);
        arguments.add((long) page * size);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM performances" + where
                        + " ORDER BY price_state IS NULL, sort_amount IS NULL, sort_amount, start_date, name, id"
                        + " LIMIT ? OFFSET ?",
                MAPPER, arguments.toArray());
    }

    private static String where(Search search, List<Object> arguments) {
        StringBuilder where = new StringBuilder(
                " WHERE end_date >= ? AND start_date <= ? AND (missing_since IS NULL OR missing_since > ?)");
        arguments.add(Date.valueOf(search.from()));
        arguments.add(Date.valueOf(search.to()));
        arguments.add(Timestamp.from(search.confirmedAfter()));
        if (search.regionId() != null) {
            where.append(" AND region_id = ?");
            arguments.add(search.regionId());
        }
        if (search.keyword() != null) {
            String pattern = "%" + search.keyword().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND (name LIKE ? ESCAPE '!' OR venue_name LIKE ? ESCAPE '!')");
            arguments.add(pattern);
            arguments.add(pattern);
        }
        return where.toString();
    }

    public Optional<PerformanceRecord> find(long id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM performances WHERE id = ?", MAPPER, id)
                .stream().findFirst();
    }

    public List<PerformanceRecord> findAll(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM performances WHERE id IN ("
                        + String.join(", ", Collections.nCopies(ids.size(), "?")) + ")",
                MAPPER, ids.toArray());
    }

    /** 담는 동안 정리 작업이 지우지 못하게 잠근다. */
    public Optional<PerformanceRecord> lock(long id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM performances WHERE id = ? FOR UPDATE", MAPPER, id)
                .stream().findFirst();
    }

    public void upsert(List<Listed> rows, Instant seenAt) {
        Timestamp now = Timestamp.from(seenAt);
        jdbcTemplate.batchUpdate(
                """
                INSERT INTO performances
                    (external_id, name, venue_name, region_id, sigungu_name, genre_name, start_date, end_date,
                     last_seen_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) AS new
                ON DUPLICATE KEY UPDATE
                    name = new.name, venue_name = new.venue_name, region_id = new.region_id,
                    sigungu_name = new.sigungu_name, genre_name = new.genre_name,
                    start_date = new.start_date, end_date = new.end_date,
                    last_seen_at = new.last_seen_at, missing_since = NULL, updated_at = new.updated_at
                """,
                rows.stream()
                        .map(row -> new Object[] {
                                row.externalId(), row.name(), row.venueName(), row.regionId(), row.sigunguName(),
                                row.genreName(), Date.valueOf(row.startDate()), Date.valueOf(row.endDate()), now, now,
                                now})
                        .toList());
    }

    /** 수집 기간에 드는 공연 가운데 지금까지 목록에 있던 수. */
    public int countListed(LocalDate from, LocalDate to) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM performances WHERE end_date >= ? AND start_date <= ? AND missing_since IS NULL",
                Integer.class, Date.valueOf(from), Date.valueOf(to));
    }

    public int countNotSeenSince(LocalDate from, LocalDate to, Instant since) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM performances"
                        + " WHERE end_date >= ? AND start_date <= ? AND missing_since IS NULL AND last_seen_at < ?",
                Integer.class, Date.valueOf(from), Date.valueOf(to), Timestamp.from(since));
    }

    public void markMissing(LocalDate from, LocalDate to, Instant notSeenSince) {
        jdbcTemplate.update(
                "UPDATE performances SET missing_since = ?"
                        + " WHERE end_date >= ? AND start_date <= ? AND missing_since IS NULL AND last_seen_at < ?",
                Timestamp.from(notSeenSince), Date.valueOf(from), Date.valueOf(to), Timestamp.from(notSeenSince));
    }

    /** 요금 안내를 받을 공연. 한 번도 안 받은 것(시작일이 이른 순), 오래된 것 순서다. */
    public List<PerformanceRecord> findDetailDue(LocalDate today, LocalDate through, Instant checkedBefore, int limit) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM performances"
                        + " WHERE end_date >= ? AND start_date <= ? AND missing_since IS NULL"
                        + " AND (detail_checked_at IS NULL OR detail_checked_at < ?)"
                        + " ORDER BY detail_checked_at IS NOT NULL, detail_checked_at, start_date, id LIMIT ?",
                MAPPER, Date.valueOf(today), Date.valueOf(through), Timestamp.from(checkedBefore), limit);
    }

    public void saveDetail(
            long id, String priceText, String priceState, Long sortAmount, String linkUrl, Instant checkedAt) {
        jdbcTemplate.update(
                """
                UPDATE performances
                SET price_text = ?, price_state = ?, sort_amount = ?, link_url = ?, detail_checked_at = ?, updated_at = ?
                WHERE id = ?
                """,
                priceText, priceState, sortAmount, linkUrl, Timestamp.from(checkedAt), Timestamp.from(checkedAt), id);
    }

    /** 제공처에 상세가 없다. 이미 받은 안내는 남기고 확인한 시각만 적는다. */
    public void markDetailEmpty(long id, Instant checkedAt) {
        jdbcTemplate.update(
                "UPDATE performances SET price_state = COALESCE(price_state, 'UNKNOWN'), detail_checked_at = ?"
                        + " WHERE id = ?",
                Timestamp.from(checkedAt), id);
    }

    public List<PerformanceRecord> findWithPriceText(long afterId, int limit) {
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + " FROM performances WHERE id > ? AND price_text IS NOT NULL ORDER BY id LIMIT ?",
                MAPPER, afterId, limit);
    }

    public void savePrice(long id, String priceState, Long sortAmount) {
        jdbcTemplate.update(
                "UPDATE performances SET price_state = ?, sort_amount = ? WHERE id = ?", priceState, sortAmount, id);
    }

    /** 끝난 지 오래됐고 어느 여행에도 담긴 적이 없는 공연을 지운다. */
    public int deleteUnusedEndedBefore(LocalDate date) {
        // 한 문장으로 모두 지우면 trip_places의 구간을 잠근 채 다른 공연 행을 기다려 공연 담기와 교착할 수 있다
        String unused = " AND NOT EXISTS (SELECT 1 FROM trip_places p WHERE p.performance_id = performances.id)";
        int deleted = 0;
        for (Long id : jdbcTemplate.queryForList(
                "SELECT id FROM performances WHERE end_date < ?" + unused + " ORDER BY id",
                Long.class, Date.valueOf(date))) {
            deleted += jdbcTemplate.update(
                    "DELETE FROM performances WHERE id = ? AND end_date < ?" + unused, id, Date.valueOf(date));
        }
        return deleted;
    }

    public Optional<SyncState> findSyncState() {
        return jdbcTemplate.query(
                "SELECT list_completed_at, collected_through FROM performance_sync_state WHERE id = 1",
                (rs, row) -> new SyncState(
                        rs.getTimestamp("list_completed_at").toInstant(),
                        rs.getObject("collected_through", LocalDate.class))).stream().findFirst();
    }

    public void saveSyncState(SyncState state) {
        jdbcTemplate.update(
                """
                INSERT INTO performance_sync_state (id, list_completed_at, collected_through) VALUES (1, ?, ?) AS new
                ON DUPLICATE KEY UPDATE
                    list_completed_at = new.list_completed_at, collected_through = new.collected_through
                """,
                Timestamp.from(state.listCompletedAt()), Date.valueOf(state.collectedThrough()));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
