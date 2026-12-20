package com.ssafy.planner.repository;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 날짜별 호출 수. 한도 확인과 증가를 UPDATE 한 번으로 해 동시에 불러도 한도를 넘지 않는다. */
@Repository
public class DailyCallCounterRepository {
    private final JdbcTemplate jdbcTemplate;

    DailyCallCounterRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 한도가 남아 있으면 1을 더하고 true, 다 썼으면 그대로 두고 false. */
    public boolean tryIncrement(String key, LocalDate date, int limit) {
        if (increment(key, date, limit)) {
            return true;
        }
        jdbcTemplate.update(
                "INSERT IGNORE INTO daily_call_counters (usage_date, counter_key, call_count) VALUES (?, ?, 0)",
                Date.valueOf(date), key);
        return increment(key, date, limit);
    }

    public void decrement(String key, LocalDate date) {
        jdbcTemplate.update(
                "UPDATE daily_call_counters SET call_count = call_count - 1"
                        + " WHERE usage_date = ? AND counter_key = ? AND call_count > 0",
                Date.valueOf(date), key);
    }

    public int count(String key, LocalDate date) {
        List<Integer> counts = jdbcTemplate.queryForList(
                "SELECT call_count FROM daily_call_counters WHERE usage_date = ? AND counter_key = ?",
                Integer.class, Date.valueOf(date), key);
        return counts.isEmpty() ? 0 : counts.get(0);
    }

    public void deleteBefore(LocalDate date) {
        jdbcTemplate.update("DELETE FROM daily_call_counters WHERE usage_date < ?", Date.valueOf(date));
    }

    private boolean increment(String key, LocalDate date, int limit) {
        return jdbcTemplate.update(
                "UPDATE daily_call_counters SET call_count = call_count + 1"
                        + " WHERE usage_date = ? AND counter_key = ? AND call_count < ?",
                Date.valueOf(date), key, limit) > 0;
    }
}
