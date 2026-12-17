package com.ssafy.planner.repository;

import com.ssafy.planner.model.CommonBudgetRecord;
import com.ssafy.planner.model.PlaceBudgetRecord;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 예산 화면용 조회와 예산·공통 비용·장소 예상 비용 저장. */
@Repository
public class BudgetRepository {
    private final JdbcTemplate jdbcTemplate;

    BudgetRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 활성 장소별 현재/최초 예상 비용과 활성 소비 합계. `sortOrder ASC, id ASC`. */
    public List<PlaceBudgetRecord> listPlaceBudgets(long tripId) {
        return jdbcTemplate.query(
                """
                SELECT p.id, p.name, p.planned_cost, p.initial_planned_cost, p.included_in_initial_plan,
                       COALESCE((SELECT SUM(e.amount) FROM expenses e
                                 WHERE e.trip_id = p.trip_id AND e.trip_place_id = p.id
                                   AND e.deleted_at IS NULL), 0) AS spent
                FROM trip_places p
                WHERE p.trip_id = ? AND p.removed_at IS NULL
                ORDER BY p.sort_order, p.id
                """,
                (rs, row) -> new PlaceBudgetRecord(
                        rs.getLong("id"),
                        rs.getString("name"),
                        nullableLong(rs, "planned_cost"),
                        nullableLong(rs, "initial_planned_cost"),
                        rs.getBoolean("included_in_initial_plan"),
                        rs.getLong("spent")),
                tripId);
    }

    /** 저장된 공통 비용 행. 없는 유형은 맵에 없다. */
    public Map<String, CommonBudgetRecord> findCommonBudgets(long tripId) {
        Map<String, CommonBudgetRecord> rows = new HashMap<>();
        jdbcTemplate.query(
                "SELECT cost_type, planned_cost, initial_planned_cost FROM trip_common_budgets WHERE trip_id = ?",
                rs -> {
                    String type = rs.getString("cost_type");
                    rows.put(type, new CommonBudgetRecord(
                            type,
                            nullableLong(rs, "planned_cost"),
                            nullableLong(rs, "initial_planned_cost")));
                },
                tripId);
        return rows;
    }

    /** 장소 없는 활성 소비를 공통 비용 유형(lodging/transport/etc)별로 합한다. */
    public Map<String, Long> sumCommonSpent(long tripId) {
        Map<String, Long> sums = new HashMap<>();
        jdbcTemplate.query(
                """
                SELECT CASE category WHEN 'lodging' THEN 'lodging'
                                     WHEN 'transport' THEN 'transport'
                                     ELSE 'etc' END AS cost_type,
                       SUM(amount) AS spent
                FROM expenses
                WHERE trip_id = ? AND trip_place_id IS NULL AND deleted_at IS NULL
                GROUP BY cost_type
                """,
                rs -> {
                    sums.put(rs.getString("cost_type"), rs.getLong("spent"));
                },
                tripId);
        return sums;
    }

    /** 여행의 모든 활성 소비 합계(여행 기간 밖 포함). */
    public long sumSpent(long tripId) {
        Long sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM expenses WHERE trip_id = ? AND deleted_at IS NULL",
                Long.class,
                tripId);
        return sum == null ? 0 : sum;
    }

    /**
     * 고정된 최초 계획의 합계. 최초 계획에 포함된 장소 중 고정 시점에 제거되지 않았던 장소와
     * 공통 비용 최초 값을 더한다(null은 0).
     */
    public long sumInitialAllocated(long tripId, Instant frozenAt) {
        Long places = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(initial_planned_cost), 0) FROM trip_places
                WHERE trip_id = ? AND included_in_initial_plan = TRUE
                  AND (removed_at IS NULL OR removed_at > ?)
                """,
                Long.class,
                tripId,
                Timestamp.from(frozenAt));
        Long common = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(initial_planned_cost), 0) FROM trip_common_budgets WHERE trip_id = ?",
                Long.class,
                tripId);
        return (places == null ? 0 : places) + (common == null ? 0 : common);
    }

    /**
     * 현재 예산을 바꾼다. 최초 예산이 비어 있고 새 값이 null이 아니면 최초 예산도 한 번 고정한다.
     * 예산 값이 바뀌면 알림 임계 사이클용 budget_version을 올린다. trip version은 올리지 않는다.
     */
    public void updateBudget(long tripId, Long budget, boolean budgetChanged, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE trips
                SET budget = ?,
                    initial_budget = COALESCE(initial_budget, ?),
                    budget_version = budget_version + ?,
                    updated_at = ?
                WHERE id = ? AND deleted_at IS NULL
                """,
                budget,
                budget,
                budgetChanged ? 1 : 0,
                Timestamp.from(now),
                tripId);
    }

    /** 공통 비용 현재 계획을 대입한다. 새 행의 최초 값은 고정 시점에만 채워지므로 null로 둔다. */
    public void upsertCommonBudget(long tripId, String costType, Long plannedCost, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO trip_common_budgets (trip_id, cost_type, planned_cost, initial_planned_cost, updated_at)
                VALUES (?, ?, ?, NULL, ?)
                ON DUPLICATE KEY UPDATE planned_cost = VALUES(planned_cost), updated_at = VALUES(updated_at)
                """,
                tripId,
                costType,
                plannedCost,
                Timestamp.from(now));
    }

    public void updatePlacePlannedCost(long tripId, long tripPlaceId, Long plannedCost, Instant now) {
        jdbcTemplate.update(
                """
                UPDATE trip_places SET planned_cost = ?, updated_at = ?
                WHERE trip_id = ? AND id = ? AND removed_at IS NULL
                """,
                plannedCost,
                Timestamp.from(now),
                tripId,
                tripPlaceId);
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }
}
