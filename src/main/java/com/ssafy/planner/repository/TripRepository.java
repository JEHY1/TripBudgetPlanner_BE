package com.ssafy.planner.repository;
import com.ssafy.planner.model.AttractionSnapshot;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.model.RegionRecord;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;

import java.sql.Date;
import java.sql.PreparedStatement;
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

@Repository
public class TripRepository {
    private static final String TRIP_COLUMNS =
            "id, user_id, region_id, name, start_date, end_date, budget, initial_budget, initial_plan_frozen_at, "
                    + "completed_at, data_version";

    private static final RowMapper<TripRecord> TRIP_MAPPER = (rs, row) -> new TripRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            nullableLong(rs, "region_id"),
            rs.getString("name"),
            rs.getObject("start_date", LocalDate.class),
            rs.getObject("end_date", LocalDate.class),
            nullableLong(rs, "budget"),
            nullableLong(rs, "initial_budget"),
            instant(rs.getTimestamp("initial_plan_frozen_at")),
            instant(rs.getTimestamp("completed_at")),
            rs.getLong("data_version"));

    private static final RowMapper<RegionRecord> REGION_MAPPER = (rs, row) -> new RegionRecord(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"),
            nullableLong(rs, "parent_id"));

    private static final RowMapper<TripPlaceRecord> PLACE_MAPPER = (rs, row) -> new TripPlaceRecord(
            rs.getLong("id"),
            rs.getLong("trip_id"),
            nullableLong(rs, "attraction_id"),
            nullableLong(rs, "performance_id"),
            rs.getString("name"),
            rs.getString("address"),
            rs.getString("image_url"),
            nullableLong(rs, "planned_cost"),
            rs.getObject("visited_on", LocalDate.class),
            rs.getInt("sort_order"),
            instant(rs.getTimestamp("removed_at")));

    private static final RowMapper<AttractionSnapshot> ATTRACTION_MAPPER = (rs, row) -> new AttractionSnapshot(
            rs.getLong("id"),
            rs.getString("name"),
            rs.getString("address"),
            rs.getString("image_url"),
            rs.getBoolean("is_active"));

    /** 만든 사람이거나 멤버인 여행 하나. 매개변수: 여행 ID, 사용자 ID, 사용자 ID. 멤버 하위 질의는 잠그지 않는다. */
    private static final String ACCESSIBLE_FROM = """
            FROM trips t
            WHERE t.id = ?
              AND (t.user_id = ? OR EXISTS (SELECT 1 FROM trip_members m WHERE m.trip_id = t.id AND m.user_id = ?))
            """;

    private static final String ACCESSIBLE_TRIP = "t.id, t.user_id, t.region_id, t.name, t.start_date, t.end_date, "
            + "t.budget, t.initial_budget, t.initial_plan_frozen_at, t.completed_at, t.data_version " + ACCESSIBLE_FROM;

    /** 사용자가 만든 사람이거나 멤버인 여행 조건. 매개변수: 사용자 ID, 사용자 ID. */
    private static final String ACCESSIBLE_BY_USER =
            "(user_id = ? OR id IN (SELECT trip_id FROM trip_members WHERE user_id = ?))";

    private final JdbcTemplate jdbcTemplate;

    TripRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<RegionRecord> listRegions() {
        return jdbcTemplate.query(
                "SELECT id, code, name, parent_id FROM regions ORDER BY CAST(code AS UNSIGNED), id",
                REGION_MAPPER);
    }

    public boolean regionExists(long regionId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM regions WHERE id = ?)",
                Boolean.class,
                regionId));
    }

    /**
     * 사용자가 만든 사람이거나 멤버인 삭제되지 않은 여행(결정 D48). 권한 구분은 호출자({@code TripAccess})가 한다.
     * 다른 사용자의 여행, 삭제된 여행, 없는 여행은 모두 빈 값이다.
     */
    public Optional<TripRecord> findAccessibleTrip(long tripId, long userId) {
        return queryOne(
                "SELECT " + ACCESSIBLE_TRIP + " AND t.deleted_at IS NULL",
                TRIP_MAPPER,
                tripId,
                userId,
                userId);
    }

    /**
     * {@link #findAccessibleTrip}처럼 찾고 여행 행만 잠근다. 멤버면 잠근 뒤 멤버 행을 공유 잠금으로 다시 읽어, 같은 여행 행을
     * 먼저 잠그고 멤버를 지우는 작업(나가기, 내보내기)이 커밋된 뒤의 상태를 본다.
     */
    public Optional<TripRecord> lockAccessibleTrip(long tripId, long userId) {
        Optional<TripRecord> trip = queryOne(
                "SELECT " + ACCESSIBLE_TRIP + " AND t.deleted_at IS NULL FOR UPDATE OF t",
                TRIP_MAPPER,
                tripId,
                userId,
                userId);
        if (trip.isEmpty() || trip.get().userId() == userId) {
            return trip;
        }
        boolean member = !jdbcTemplate.queryForList(
                "SELECT role FROM trip_members WHERE trip_id = ? AND user_id = ? FOR SHARE",
                String.class, tripId, userId).isEmpty();
        return member ? trip : Optional.empty();
    }

    /** 소프트 삭제 여부와 관계없이 사용자가 만든 사람이거나 지금 멤버인 여행인지. 멱등성 조회의 scope 재검증용. */
    public boolean isAccessibleIncludingDeleted(long tripId, long userId) {
        return !jdbcTemplate.queryForList("SELECT t.id " + ACCESSIBLE_FROM, Long.class, tripId, userId, userId)
                .isEmpty();
    }

    /** Batch용: 소유자와 관계없이 삭제되지 않은 여행 행을 잠근다. */
    public Optional<TripRecord> lockActiveTripById(long tripId) {
        return queryOne(
                "SELECT " + TRIP_COLUMNS + " FROM trips WHERE id = ? AND deleted_at IS NULL FOR UPDATE",
                TRIP_MAPPER,
                tripId);
    }

    Optional<TripRecord> findTripById(long tripId) {
        return queryOne(
                "SELECT " + TRIP_COLUMNS + " FROM trips WHERE id = ?",
                TRIP_MAPPER,
                tripId);
    }

    public TripRecord createTrip(
            long userId,
            Long regionId,
            String name,
            LocalDate startDate,
            LocalDate endDate,
            Long budget,
            Instant planFrozenAt,
            Instant now) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO trips
                        (user_id, region_id, name, start_date, end_date, budget, initial_budget,
                         initial_plan_frozen_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            setNullableLong(statement, 2, regionId);
            statement.setString(3, name);
            statement.setDate(4, Date.valueOf(startDate));
            statement.setDate(5, Date.valueOf(endDate));
            setNullableLong(statement, 6, budget);
            setNullableLong(statement, 7, budget);
            setTimestamp(statement, 8, planFrozenAt);
            statement.setTimestamp(9, Timestamp.from(now));
            statement.setTimestamp(10, Timestamp.from(now));
            return statement;
        }, keyHolder);
        long id = Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Trip insert returned no id."))
                .longValue();
        return findTripById(id).orElseThrow(() -> new IllegalStateException("Created trip was not readable."));
    }

    public List<TripRecord> listTrips(long userId, String status, LocalDate today, int page, int size) {
        String statusExpression = statusCaseExpression();
        List<Object> arguments = new ArrayList<>();
        String where = " WHERE " + ACCESSIBLE_BY_USER + " AND deleted_at IS NULL";
        arguments.add(userId);
        arguments.add(userId);
        if (status != null) {
            where += " AND " + statusExpression + " = ?";
            arguments.add(today);
            arguments.add(status);
        }
        arguments.add(size);
        arguments.add((long) page * size);
        return jdbcTemplate.query(
                "SELECT " + TRIP_COLUMNS + " FROM trips" + where + " ORDER BY start_date, id LIMIT ? OFFSET ?",
                TRIP_MAPPER,
                arguments.toArray());
    }

    public long countTrips(long userId, String status, LocalDate today) {
        String where = " WHERE " + ACCESSIBLE_BY_USER + " AND deleted_at IS NULL";
        List<Object> arguments = new ArrayList<>();
        arguments.add(userId);
        arguments.add(userId);
        if (status != null) {
            where += " AND " + statusCaseExpression() + " = ?";
            arguments.add(today);
            arguments.add(status);
        }
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trips" + where,
                Long.class,
                arguments.toArray());
        return count == null ? 0 : count;
    }

    /** 접근 검사와 행 잠금은 호출자가 끝냈다. 아래 갱신들도 같다. */
    public int updateTrip(
            long tripId,
            long expectedVersion,
            String name,
            Long regionId,
            LocalDate startDate,
            LocalDate endDate,
            Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trips
                SET name = ?, region_id = ?, start_date = ?, end_date = ?,
                    updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND data_version = ? AND completed_at IS NULL AND deleted_at IS NULL
                """,
                name,
                regionId,
                Date.valueOf(startDate),
                Date.valueOf(endDate),
                Timestamp.from(now),
                tripId,
                expectedVersion);
    }

    public int completeTrip(long tripId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trips
                SET completed_at = ?, updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND completed_at IS NULL AND deleted_at IS NULL
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                tripId);
    }

    public int reopenTrip(long tripId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trips
                SET completed_at = NULL, updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND completed_at IS NOT NULL AND deleted_at IS NULL
                """,
                Timestamp.from(now),
                tripId);
    }

    public void freezeInitialPlan(long tripId, Instant frozenAt, Instant updatedAt) {
        int updated = jdbcTemplate.update(
                """
                UPDATE trips
                SET initial_budget = COALESCE(initial_budget, budget),
                    initial_plan_frozen_at = ?, updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND initial_plan_frozen_at IS NULL AND deleted_at IS NULL
                """,
                Timestamp.from(frozenAt),
                Timestamp.from(updatedAt),
                tripId);
        if (updated == 0) {
            return;
        }
        // 여행 번호만으로 UPDATE하면 색인의 빈 구간까지 잠겨, 이어서 장소나 공통 비용을 넣는 다른 여행과 교착한다.
        // 있는 행을 찾아 기본 키로 하나씩 고친다.
        List<Long> placeIds = jdbcTemplate.queryForList(
                "SELECT id FROM trip_places WHERE trip_id = ? AND included_in_initial_plan = FALSE ORDER BY id",
                Long.class, tripId);
        jdbcTemplate.batchUpdate(
                """
                UPDATE trip_places
                SET initial_planned_cost = planned_cost, included_in_initial_plan = TRUE, updated_at = ?
                WHERE id = ?
                """,
                placeIds.stream().map(id -> new Object[] {Timestamp.from(updatedAt), id}).toList());
        List<String> costTypes = jdbcTemplate.queryForList(
                "SELECT cost_type FROM trip_common_budgets WHERE trip_id = ? ORDER BY cost_type", String.class, tripId);
        jdbcTemplate.batchUpdate(
                """
                UPDATE trip_common_budgets
                SET initial_planned_cost = planned_cost, updated_at = ?
                WHERE trip_id = ? AND cost_type = ?
                """,
                costTypes.stream().map(type -> new Object[] {Timestamp.from(updatedAt), tripId, type}).toList());
    }

    public List<Long> findUnfrozenStartedTripIds(LocalDate today, Long userId) {
        if (userId == null) {
            return jdbcTemplate.query(
                    """
                    SELECT id FROM trips
                    WHERE start_date <= ? AND initial_plan_frozen_at IS NULL AND deleted_at IS NULL
                    ORDER BY id
                    """,
                    (rs, row) -> rs.getLong("id"),
                    Date.valueOf(today));
        }
        return jdbcTemplate.query(
                """
                SELECT id FROM trips
                WHERE (user_id = ? OR id IN (SELECT trip_id FROM trip_members WHERE user_id = ?))
                  AND start_date <= ? AND initial_plan_frozen_at IS NULL AND deleted_at IS NULL
                ORDER BY id
                """,
                (rs, row) -> rs.getLong("id"),
                userId,
                userId,
                Date.valueOf(today));
    }

    public boolean hasVisitOutsideDates(long tripId, LocalDate startDate, LocalDate endDate) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                """
                SELECT EXISTS(
                    SELECT 1 FROM trip_places
                    WHERE trip_id = ? AND visited_on IS NOT NULL
                      AND (visited_on < ? OR visited_on > ?)
                )
                """,
                Boolean.class,
                tripId,
                Date.valueOf(startDate),
                Date.valueOf(endDate)));
    }

    public Optional<AttractionSnapshot> lockAttraction(long attractionId) {
        return queryOne(
                """
                SELECT id, name, address, image_url, is_active
                FROM attractions WHERE id = ? FOR UPDATE
                """,
                ATTRACTION_MAPPER,
                attractionId);
    }

    public Optional<TripPlaceRecord> findTripPlace(long tripId, long tripPlaceId) {
        return queryOne(
                """
                SELECT id, trip_id, attraction_id, performance_id, name, address, image_url, planned_cost,
                       visited_on, sort_order, removed_at
                FROM trip_places WHERE trip_id = ? AND id = ?
                """,
                PLACE_MAPPER,
                tripId,
                tripPlaceId);
    }

    /**
     * 뺀 장소도 찾는다. 여행 행을 잠근 뒤에 부른다. 장소를 쓰는 쪽은 모두 여행 행을 먼저 잠그므로 그것으로 중복을 막는다.
     * {@code FOR UPDATE}를 붙이지 않는다. 없는 행을 잠그면 색인의 빈 구간이 잠겨 다른 여행의 담기와 교착한다.
     */
    public Optional<TripPlaceRecord> findTripPlaceByAttraction(long tripId, long attractionId) {
        return queryOne(
                """
                SELECT id, trip_id, attraction_id, performance_id, name, address, image_url, planned_cost,
                       visited_on, sort_order, removed_at
                FROM trip_places
                WHERE trip_id = ? AND attraction_id = ?
                """,
                PLACE_MAPPER,
                tripId,
                attractionId);
    }

    /** {@link #findTripPlaceByAttraction}과 같은 조건에서 부른다. */
    public Optional<TripPlaceRecord> findTripPlaceByPerformance(long tripId, long performanceId) {
        return queryOne(
                """
                SELECT id, trip_id, attraction_id, performance_id, name, address, image_url, planned_cost,
                       visited_on, sort_order, removed_at
                FROM trip_places
                WHERE trip_id = ? AND performance_id = ?
                """,
                PLACE_MAPPER,
                tripId,
                performanceId);
    }

    public List<TripPlaceRecord> listTripPlaces(long tripId) {
        return jdbcTemplate.query(
                """
                SELECT id, trip_id, attraction_id, performance_id, name, address, image_url, planned_cost,
                       visited_on, sort_order, removed_at
                FROM trip_places
                WHERE trip_id = ? AND removed_at IS NULL
                ORDER BY sort_order, id
                """,
                PLACE_MAPPER,
                tripId);
    }

    public TripPlaceRecord createTripPlace(long tripId, AttractionSnapshot attraction, Instant now) {
        return createTripPlace(tripId, attraction.id(), null,
                attraction.name(), attraction.address(), attraction.imageUrl(), now);
    }

    /** 공연장 이름을 주소 자리에 둔다. 포스터는 이용 권리를 확인하지 못해 저장하지 않는다. */
    public TripPlaceRecord createTripPlace(long tripId, PerformanceRecord performance, Instant now) {
        return createTripPlace(tripId, null, performance.id(), performance.name(), performance.venueName(), null, now);
    }

    private TripPlaceRecord createTripPlace(
            long tripId, Long attractionId, Long performanceId, String name, String address, String imageUrl,
            Instant now) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO trip_places
                        (trip_id, attraction_id, performance_id, name, address, image_url, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, tripId);
            setNullableLong(statement, 2, attractionId);
            setNullableLong(statement, 3, performanceId);
            statement.setString(4, name);
            statement.setString(5, address);
            statement.setString(6, imageUrl);
            statement.setTimestamp(7, Timestamp.from(now));
            statement.setTimestamp(8, Timestamp.from(now));
            return statement;
        }, keyHolder);
        long id = Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Trip place insert returned no id."))
                .longValue();
        return findTripPlace(tripId, id)
                .orElseThrow(() -> new IllegalStateException("Created trip place was not readable."));
    }

    public TripPlaceRecord restoreTripPlace(long tripId, long tripPlaceId, Instant now) {
        jdbcTemplate.update(
                "UPDATE trip_places SET removed_at = NULL, updated_at = ? WHERE trip_id = ? AND id = ?",
                Timestamp.from(now),
                tripId,
                tripPlaceId);
        return findTripPlace(tripId, tripPlaceId)
                .orElseThrow(() -> new IllegalStateException("Restored trip place was not readable."));
    }

    public TripPlaceRecord updateTripPlace(
            long tripId,
            long tripPlaceId,
            LocalDate visitedOn,
            Integer sortOrder,
            Instant now) {
        jdbcTemplate.update(
                """
                UPDATE trip_places
                SET visited_on = ?, sort_order = ?, updated_at = ?
                WHERE trip_id = ? AND id = ? AND removed_at IS NULL
                """,
                visitedOn == null ? null : Date.valueOf(visitedOn),
                sortOrder,
                Timestamp.from(now),
                tripId,
                tripPlaceId);
        return findTripPlace(tripId, tripPlaceId)
                .orElseThrow(() -> new IllegalStateException("Updated trip place was not readable."));
    }

    public boolean removeTripPlace(long tripId, long tripPlaceId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trip_places
                SET removed_at = ?, updated_at = ?
                WHERE trip_id = ? AND id = ? AND removed_at IS NULL
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                tripId,
                tripPlaceId) == 1;
    }

    public int bumpTripVersion(long tripId, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trips SET updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND deleted_at IS NULL
                """,
                Timestamp.from(now),
                tripId);
    }

    public int softDeleteTrip(long tripId, long expectedVersion, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE trips
                SET deleted_at = ?, updated_at = ?, data_version = data_version + 1
                WHERE id = ? AND data_version = ? AND deleted_at IS NULL
                """,
                Timestamp.from(now),
                Timestamp.from(now),
                tripId,
                expectedVersion);
    }

    private static String statusCaseExpression() {
        return "CASE WHEN completed_at IS NOT NULL THEN 'COMPLETED' "
                + "WHEN start_date > ? THEN 'PLANNING' ELSE 'ONGOING' END";
    }

    private <T> Optional<T> queryOne(String sql, RowMapper<T> mapper, Object... args) {
        return jdbcTemplate.query(sql, mapper, args).stream().findFirst();
    }

    private static Long nullableLong(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static void setNullableLong(PreparedStatement statement, int index, Long value)
            throws java.sql.SQLException {
        if (value == null) {
            statement.setNull(index, java.sql.Types.BIGINT);
        } else {
            statement.setLong(index, value);
        }
    }

    private static void setTimestamp(PreparedStatement statement, int index, Instant value)
            throws java.sql.SQLException {
        if (value == null) {
            statement.setNull(index, java.sql.Types.TIMESTAMP);
        } else {
            statement.setTimestamp(index, Timestamp.from(value));
        }
    }
}
