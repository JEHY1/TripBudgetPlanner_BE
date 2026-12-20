package com.ssafy.planner.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 회원 탈퇴의 물리 삭제(결정 D38). 사용자와 연결된 표를 새로 만들면 여기와
 * {@code docs/데이터_모델_및_배치_명세.md} 3.8에 함께 추가한다(빠뜨리면 AccountWithdrawalIntegrationTest가 실패한다).
 */
@Repository
public class AccountWithdrawalRepository {
    /** 외래키의 자식부터. 매개변수는 모두 사용자 ID 하나다. */
    private static final List<String> DELETES = List.of(
            """
            DELETE d FROM notification_deliveries d
            JOIN notifications n ON n.id = d.notification_id WHERE n.user_id = ?
            """,
            "DELETE FROM push_subscriptions WHERE user_id = ?",
            "DELETE FROM notifications WHERE user_id = ?",
            "DELETE FROM notification_preferences WHERE user_id = ?",
            "DELETE FROM receipts WHERE user_id = ?",
            """
            DELETE s FROM ai_summaries s
            JOIN reports r ON r.id = s.report_id JOIN trips t ON t.id = r.trip_id WHERE t.user_id = ?
            """,
            "DELETE r FROM reports r JOIN trips t ON t.id = r.trip_id WHERE t.user_id = ?",
            "DELETE e FROM expenses e JOIN trips t ON t.id = e.trip_id WHERE t.user_id = ?",
            "DELETE b FROM trip_common_budgets b JOIN trips t ON t.id = b.trip_id WHERE t.user_id = ?",
            "DELETE p FROM trip_places p JOIN trips t ON t.id = p.trip_id WHERE t.user_id = ?",
            "DELETE FROM chat_turns WHERE user_id = ?",
            "DELETE FROM chat_conversations WHERE user_id = ?",
            "DELETE FROM chat_daily_usage WHERE user_id = ?",
            "DELETE FROM trips WHERE user_id = ?",
            "DELETE FROM idempotency_operations WHERE user_id = ?",
            // 회전한 세션은 다음 세션을 가리킨다(replaced_by_id). 참조를 먼저 끊어야 순서와 관계없이 지워진다.
            "UPDATE refresh_sessions SET replaced_by_id = NULL WHERE user_id = ?",
            "DELETE FROM refresh_sessions WHERE user_id = ?",
            "DELETE FROM users WHERE id = ?");

    private final JdbcTemplate jdbcTemplate;

    AccountWithdrawalRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 사용자 행을 배타 잠금으로 잡고 지금 비밀번호 해시를 돌려준다. 사용자를 참조하는 행을 넣는 다른 트랜잭션은 외래키 검사
     * 때문에 여기서 기다리고, 탈퇴가 커밋되면 실패한다. 이미 넣은 트랜잭션은 끝날 때까지 탈퇴가 기다린다.
     */
    public Optional<String> lockUser(long userId) {
        return jdbcTemplate.queryForList(
                        "SELECT password_hash FROM users WHERE id = ? FOR UPDATE", String.class, userId)
                .stream()
                .findFirst();
    }

    /** 삭제된 여행을 포함해 모든 여행 행을 잠근다. 여행 행만 잠그고 쓰는 작업(소비 수정, 23:00 배치 등)이 먼저 끝나게 한다. */
    public void lockTrips(long userId) {
        jdbcTemplate.queryForList("SELECT id FROM trips WHERE user_id = ? ORDER BY id FOR UPDATE", Long.class, userId);
    }

    /** {@link #lockUser}와 {@link #lockTrips} 뒤에 부른다. */
    public void deleteAll(long userId) {
        for (String sql : DELETES) {
            jdbcTemplate.update(sql, userId);
        }
    }
}
