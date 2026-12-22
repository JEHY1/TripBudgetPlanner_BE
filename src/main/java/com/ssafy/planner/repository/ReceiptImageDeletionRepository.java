package com.ssafy.planner.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** DB 행이 이미 지워진 영수증 이미지의 저장소 삭제 대기열. 저장소에서 지운 뒤에만 행을 없앤다. */
@Repository
public class ReceiptImageDeletionRepository {
    private final JdbcTemplate jdbcTemplate;

    ReceiptImageDeletionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 사용자가 올린 영수증과 사용자가 만든 여행의 영수증(멤버가 올린 것 포함, 결정 D48) 중 저장소에 이미지가 남은 것을 모두 넣는다.
     * receipts를 지우기 전에 같은 트랜잭션에서 부른다.
     */
    public void enqueueAllOf(long userId, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO receipt_image_deletions (storage_key, next_attempt_at)
                SELECT r.storage_key, ? FROM receipts r
                LEFT JOIN trips t ON t.id = r.trip_id
                WHERE (r.user_id = ? OR t.user_id = ?) AND r.image_deleted_at IS NULL
                ON DUPLICATE KEY UPDATE next_attempt_at = VALUES(next_attempt_at)
                """,
                Timestamp.from(now),
                userId,
                userId);
    }

    public List<PendingDeletion> due(Instant now, int limit) {
        return jdbcTemplate.query(
                """
                SELECT id, storage_key, attempt_count FROM receipt_image_deletions
                WHERE next_attempt_at <= ?
                ORDER BY next_attempt_at, id
                LIMIT ?
                """,
                (rs, row) -> new PendingDeletion(
                        rs.getLong("id"), rs.getString("storage_key"), rs.getInt("attempt_count")),
                Timestamp.from(now),
                limit);
    }

    public void remove(long id) {
        jdbcTemplate.update("DELETE FROM receipt_image_deletions WHERE id = ?", id);
    }

    public void postpone(long id, Instant nextAttemptAt) {
        jdbcTemplate.update(
                """
                UPDATE receipt_image_deletions
                SET attempt_count = attempt_count + 1, next_attempt_at = ?
                WHERE id = ?
                """,
                Timestamp.from(nextAttemptAt),
                id);
    }

    public record PendingDeletion(long id, String storageKey, int attemptCount) {
    }
}
