package com.ssafy.planner.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 회원 탈퇴의 물리 삭제(결정 D38). 사용자와 연결된 표를 새로 만들면 여기와
 * {@code docs/데이터_모델_및_배치_명세.md} 3.8에 함께 추가한다(빠뜨리면 AccountWithdrawalIntegrationTest가 실패한다).
 */
@Repository
public class AccountWithdrawalRepository {
    /**
     * 외래키의 자식부터. 매개변수는 모두 사용자 ID 하나이며 SQL의 {@code ?}마다 같은 값을 넣는다.
     * 여행 공유(결정 D48): "내 여행"은 내가 만든 여행(trips.user_id)이다. 내 여행에 딸린 것은 멤버가 만든 행(알림, 영수증, 챗봇
     * 대화)까지 여행 기준으로 지우고, 남의 여행에 내가 남긴 것은 내 것만 지운다. 남의 여행에 기록한 지출은 남기고
     * 기록한 사람만 비워 "탈퇴한 사용자"로 보이게 한다(V20). 멤버가 있는 여행은 이 앞에서 {@link #transferSharedTrips}로
     * 넘기므로 여기서는 남의 여행으로 다뤄진다(탈퇴한 사람의 행만 지운다).
     */
    private static final List<String> DELETES = List.of(
            """
            DELETE d FROM notification_deliveries d
            JOIN notifications n ON n.id = d.notification_id
            LEFT JOIN trips t ON t.id = n.trip_id
            WHERE n.user_id = ? OR t.user_id = ?
            """,
            "DELETE FROM push_subscriptions WHERE user_id = ?",
            "DELETE n FROM notifications n LEFT JOIN trips t ON t.id = n.trip_id WHERE n.user_id = ? OR t.user_id = ?",
            "DELETE FROM notification_preferences WHERE user_id = ?",
            "DELETE r FROM receipts r LEFT JOIN trips t ON t.id = r.trip_id WHERE r.user_id = ? OR t.user_id = ?",
            """
            DELETE s FROM ai_summaries s
            JOIN reports r ON r.id = s.report_id JOIN trips t ON t.id = r.trip_id WHERE t.user_id = ?
            """,
            "DELETE r FROM reports r JOIN trips t ON t.id = r.trip_id WHERE t.user_id = ?",
            "DELETE e FROM expenses e JOIN trips t ON t.id = e.trip_id WHERE t.user_id = ?",
            "UPDATE expenses SET recorded_by_user_id = NULL WHERE recorded_by_user_id = ?",
            "DELETE b FROM trip_common_budgets b JOIN trips t ON t.id = b.trip_id WHERE t.user_id = ?",
            "DELETE p FROM trip_places p JOIN trips t ON t.id = p.trip_id WHERE t.user_id = ?",
            "DELETE i FROM trip_invitations i JOIN trips t ON t.id = i.trip_id WHERE t.user_id = ?",
            "DELETE FROM trip_invitations WHERE invitee_user_id = ? OR pending_invitee_user_id = ?",
            "UPDATE trip_invitations SET inviter_user_id = NULL WHERE inviter_user_id = ?",
            "UPDATE trip_invitations SET accepted_user_id = NULL WHERE accepted_user_id = ?",
            "DELETE m FROM trip_members m JOIN trips t ON t.id = m.trip_id WHERE t.user_id = ?",
            "DELETE FROM trip_members WHERE user_id = ?",
            "UPDATE trip_members SET invited_by_user_id = NULL WHERE invited_by_user_id = ?",
            // 내 여행의 멤버 대화는 질문 기록을 남기고(같은 키 재전송 대비) 내용만 지운 뒤 대화를 지운다(ChatRepository와 같은 방식).
            """
            UPDATE chat_turns ct
            JOIN chat_conversations c ON c.id = ct.conversation_id
            JOIN trips t ON t.id = c.trip_id
            SET ct.state = 'FAILED', ct.error_code = 'TRIP_DELETED', ct.conversation_id = NULL, ct.question = NULL,
                ct.answer = NULL, ct.places = NULL, ct.notices = NULL, ct.sources = NULL
            WHERE t.user_id = ? AND c.user_id <> t.user_id
            """,
            "DELETE c FROM chat_conversations c JOIN trips t ON t.id = c.trip_id WHERE t.user_id = ? AND c.user_id <> t.user_id",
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

    /**
     * 삭제된 여행을 포함해 내가 만든 여행과 멤버인 여행의 행을 ID 순서로 잠근다. 여행 행만 잠그고 쓰는 작업(소비 수정,
     * 23:00 배치 등)이 먼저 끝나게 한다. 멤버 하위 질의는 잠그지 않는다.
     */
    public void lockTrips(long userId) {
        jdbcTemplate.queryForList(
                """
                SELECT id FROM trips
                WHERE user_id = ? OR id IN (SELECT trip_id FROM trip_members WHERE user_id = ?)
                ORDER BY id FOR UPDATE
                """,
                Long.class, userId, userId);
    }

    /**
     * 삭제되지 않았고 멤버가 있는 내 여행을 가장 먼저 참여한 멤버(같으면 사용자 ID가 작은 사람)에게 넘긴다(결정 D48).
     * 넘겨받은 사람은 멤버 행에서 빠지고 만든 사람이 된다. 대기 중인 초대(모두 탈퇴한 사람이 보낸 것)는 취소한다.
     * 여행 버전을 올려 열려 있는 화면이 다시 읽게 한다. {@link #lockTrips} 뒤, {@link #deleteAll} 앞에 부른다.
     */
    public List<Transfer> transferSharedTrips(long userId, Instant now) {
        Timestamp at = Timestamp.from(now);
        List<Transfer> transfers = new ArrayList<>();
        // 잠금 읽기로 최신 행을 본다. 일반 SELECT는 트랜잭션 앞부분의 스냅숏을 읽어, 방금 들어오거나 나간 멤버를 놓친다.
        List<Map<String, Object>> trips = jdbcTemplate.queryForList(
                "SELECT t.id, t.name FROM trips t WHERE t.user_id = ? AND t.deleted_at IS NULL ORDER BY t.id FOR UPDATE",
                userId);
        for (Map<String, Object> trip : trips) {
            long tripId = ((Number) trip.get("id")).longValue();
            Long heir = jdbcTemplate.queryForList(
                    "SELECT user_id FROM trip_members WHERE trip_id = ? ORDER BY joined_at, user_id LIMIT 1 FOR SHARE",
                    Long.class, tripId).stream().findFirst().orElse(null);
            if (heir == null) {
                continue;
            }
            jdbcTemplate.update(
                    "UPDATE trips SET user_id = ?, data_version = data_version + 1, updated_at = ? WHERE id = ?",
                    heir, at, tripId);
            jdbcTemplate.update("DELETE FROM trip_members WHERE trip_id = ? AND user_id = ?", tripId, heir);
            // 여행 번호로 UPDATE하면 색인 끝의 간격까지 잠가 다른 여행의 초대와 교착한다. 찾은 행을 기본 키로 고친다.
            for (long invitationId : jdbcTemplate.queryForList(
                    "SELECT id FROM trip_invitations WHERE trip_id = ? AND status = 'PENDING'", Long.class, tripId)) {
                jdbcTemplate.update(
                        """
                        UPDATE trip_invitations
                        SET status = 'CANCELLED', pending_invitee_user_id = NULL, responded_at = ?
                        WHERE id = ? AND status = 'PENDING'
                        """,
                        at, invitationId);
            }
            transfers.add(new Transfer(tripId, heir, (String) trip.get("name")));
        }
        return transfers;
    }

    public record Transfer(long tripId, long newOwnerId, String tripName) {
    }

    /** {@link #lockUser}와 {@link #lockTrips} 뒤에 부른다. */
    public void deleteAll(long userId) {
        for (String sql : DELETES) {
            Object[] arguments = new Object[(int) sql.chars().filter(c -> c == '?').count()];
            java.util.Arrays.fill(arguments, userId);
            jdbcTemplate.update(sql, arguments);
        }
    }
}
