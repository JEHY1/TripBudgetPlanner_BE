package com.ssafy.planner.repository;

import com.ssafy.planner.model.ExpenseRecord;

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

/** 소비 원장. 기본 조회와 집계는 소프트 삭제(`deleted_at`)된 소비를 제외한다. */
@Repository
public class ExpenseRepository {
    private static final String COLUMNS =
            "e.id, e.trip_id, e.trip_place_id, e.place_name, e.merchant_name, r.id AS receipt_id, e.category, e.amount, "
                    + "e.spent_on, e.memo, e.created_at, e.updated_at, e.version, e.recorded_by_tracked, "
                    + "e.recorded_by_user_id, ru.nickname AS recorded_by_nickname, ru.login_id AS recorded_by_login_id";
    private static final String FROM =
            " FROM expenses e LEFT JOIN receipts r ON r.expense_id = e.id"
                    + " LEFT JOIN users ru ON ru.id = e.recorded_by_user_id";

    private static final RowMapper<ExpenseRecord> MAPPER = (rs, row) -> new ExpenseRecord(
            rs.getLong("id"),
            rs.getLong("trip_id"),
            nullableLong(rs, "trip_place_id"),
            rs.getString("place_name"),
            rs.getString("merchant_name"),
            nullableLong(rs, "receipt_id"),
            rs.getString("category"),
            rs.getLong("amount"),
            rs.getObject("spent_on", LocalDate.class),
            rs.getString("memo"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant(),
            rs.getLong("version"),
            rs.getBoolean("recorded_by_tracked"),
            nullableLong(rs, "recorded_by_user_id"),
            rs.getString("recorded_by_nickname"),
            rs.getString("recorded_by_login_id"));

    private final JdbcTemplate jdbcTemplate;

    ExpenseRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ExpenseRecord> findActive(long tripId, long expenseId, boolean lock) {
        String sql = "SELECT " + COLUMNS + FROM
                + " WHERE e.trip_id = ? AND e.id = ? AND e.deleted_at IS NULL" + (lock ? " FOR UPDATE" : "");
        return jdbcTemplate.query(sql, MAPPER, tripId, expenseId).stream().findFirst();
    }

    public List<ExpenseRecord> search(long tripId, ExpenseFilter filter, int page, int size) {
        List<Object> args = new ArrayList<>();
        String where = where(tripId, filter, args);
        args.add(size);
        args.add((long) page * size);
        return jdbcTemplate.query(
                "SELECT " + COLUMNS + FROM + where
                        + " ORDER BY e.spent_on DESC, e.created_at DESC, e.id DESC LIMIT ? OFFSET ?",
                MAPPER,
                args.toArray());
    }

    public long count(long tripId, ExpenseFilter filter) {
        List<Object> args = new ArrayList<>();
        String where = where(tripId, filter, args);
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*)" + FROM + where, Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    public long insert(
            long tripId,
            Long tripPlaceId,
            String placeName,
            String merchantName,
            String category,
            long amount,
            LocalDate spentOn,
            String memo,
            long recordedBy,
            Instant now) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO expenses
                        (trip_id, trip_place_id, place_name, merchant_name, category, amount, spent_on, memo,
                         recorded_by_user_id, recorded_by_tracked, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, tripId);
            if (tripPlaceId == null) {
                statement.setNull(2, java.sql.Types.BIGINT);
            } else {
                statement.setLong(2, tripPlaceId);
            }
            statement.setString(3, placeName);
            statement.setString(4, merchantName);
            statement.setString(5, category);
            statement.setLong(6, amount);
            statement.setDate(7, Date.valueOf(spentOn));
            statement.setString(8, memo);
            statement.setLong(9, recordedBy);
            statement.setTimestamp(10, Timestamp.from(now));
            statement.setTimestamp(11, Timestamp.from(now));
            return statement;
        }, keyHolder);
        return Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Expense insert returned no id."))
                .longValue();
    }

    /** 상호 스냅샷(`merchant_name`)은 바꾸지 않는다. */
    public int update(
            long tripId,
            long expenseId,
            long expectedVersion,
            Long tripPlaceId,
            String placeName,
            String category,
            long amount,
            LocalDate spentOn,
            String memo,
            Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE expenses
                SET trip_place_id = ?, place_name = ?, category = ?, amount = ?, spent_on = ?, memo = ?,
                    updated_at = ?, version = version + 1
                WHERE trip_id = ? AND id = ? AND version = ? AND deleted_at IS NULL
                """,
                tripPlaceId,
                placeName,
                category,
                amount,
                Date.valueOf(spentOn),
                memo,
                Timestamp.from(now),
                tripId,
                expenseId,
                expectedVersion);
    }

    public int softDelete(long tripId, long expenseId, long expectedVersion, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE expenses
                SET deleted_at = ?, updated_at = ?, version = version + 1
                WHERE trip_id = ? AND id = ? AND version = ? AND deleted_at IS NULL
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                tripId,
                expenseId,
                expectedVersion);
    }

    /** 이 여행의 제거되지 않은 저장 장소 이름. 없거나 제거됐으면 빈 값. */
    public Optional<String> findActivePlaceName(long tripId, long tripPlaceId) {
        return jdbcTemplate.queryForList(
                        "SELECT name FROM trip_places WHERE trip_id = ? AND id = ? AND removed_at IS NULL",
                        String.class,
                        tripId,
                        tripPlaceId)
                .stream()
                .findFirst();
    }

    private static String where(long tripId, ExpenseFilter filter, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE e.trip_id = ? AND e.deleted_at IS NULL");
        args.add(tripId);
        if (filter.from() != null) {
            where.append(" AND e.spent_on >= ?");
            args.add(Date.valueOf(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND e.spent_on <= ?");
            args.add(Date.valueOf(filter.to()));
        }
        if (filter.category() != null) {
            where.append(" AND e.category = ?");
            args.add(filter.category());
        }
        if (filter.keyword() != null) {
            String pattern = "%" + escapeLike(filter.keyword().toLowerCase(java.util.Locale.ROOT)) + "%";
            where.append(" AND (LOWER(e.memo) LIKE ? OR LOWER(e.place_name) LIKE ?"
                    + " OR LOWER(e.merchant_name) LIKE ?)");
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        return where.toString();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    /** 목록 조회 조건. null 필드는 조건 없음. */
    public record ExpenseFilter(LocalDate from, LocalDate to, String category, String keyword) {
    }
}
