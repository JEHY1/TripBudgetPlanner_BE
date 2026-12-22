package com.ssafy.planner.repository;

import com.ssafy.planner.model.ChatConversationRecord;
import com.ssafy.planner.model.ChatTurnRecord;
import com.ssafy.planner.service.TimeIdCursor;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 챗봇 대화, 질문, 하루 사용량. 모든 조회와 변경은 사용자 ID로 범위를 좁힌다. */
@Repository
public class ChatRepository {
    private static final String TURN_COLUMNS = "id, conversation_id, request_fingerprint, state, error_code,"
            + " question, answer, places, notices, sources, created_at";
    private static final RowMapper<ChatTurnRecord> TURN_MAPPER = (rs, row) -> new ChatTurnRecord(
            rs.getLong("id"),
            rs.getObject("conversation_id", Long.class),
            rs.getBytes("request_fingerprint"),
            rs.getString("state"),
            rs.getString("error_code"),
            rs.getString("question"),
            rs.getString("answer"),
            rs.getString("places"),
            rs.getString("notices"),
            rs.getString("sources"),
            rs.getTimestamp("created_at").toInstant());
    /** 대화를 지운 이유. 지운 질문을 같은 키로 다시 보냈을 때 어느 쪽이 없는지 알린다. */
    public static final String CONVERSATION_DELETED = "DELETED";
    public static final String TRIP_DELETED = "TRIP_DELETED";
    private static final String ERASE_TURNS = """
            UPDATE chat_turns
            SET state = 'FAILED', error_code = ?, conversation_id = NULL, question = NULL, answer = NULL,
                places = NULL, notices = NULL, sources = NULL
            """;
    private static final String CONVERSATION_SELECT = """
            SELECT c.id, t.id AS trip_id, c.scope_trip_id, c.title, c.created_at, c.last_message_at
            FROM chat_conversations c
            LEFT JOIN trips t ON t.id = c.trip_id AND t.deleted_at IS NULL
            WHERE c.user_id = ?
            """;
    private static final RowMapper<ChatConversationRecord> CONVERSATION_MAPPER =
            (rs, row) -> new ChatConversationRecord(
                    rs.getLong("id"),
                    rs.getObject("trip_id", Long.class),
                    rs.getObject("scope_trip_id", Long.class),
                    rs.getString("title"),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("last_message_at").toInstant());

    private final JdbcTemplate jdbcTemplate;

    ChatRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 탈퇴와 순서를 맞추기 위해 챗봇의 쓰기 트랜잭션은 사용자 행부터 잠근다. 탈퇴한 사용자면 false. */
    public boolean lockUserShared(long userId) {
        return !jdbcTemplate.queryForList("SELECT id FROM users WHERE id = ? FOR SHARE", Long.class, userId).isEmpty();
    }

    /** 그날의 사용량 행을 만들거나 잠그고 지금 값을 돌려준다. 같은 사용자의 질문 접수는 여기서 한 줄로 선다. */
    public int lockUsage(long userId, LocalDate date) {
        jdbcTemplate.update(
                """
                INSERT INTO chat_daily_usage (user_id, usage_date, request_count) VALUES (?, ?, 0)
                ON DUPLICATE KEY UPDATE request_count = request_count
                """,
                userId, Date.valueOf(date));
        return Objects.requireNonNull(jdbcTemplate.queryForObject(
                "SELECT request_count FROM chat_daily_usage WHERE user_id = ? AND usage_date = ? FOR UPDATE",
                Integer.class, userId, Date.valueOf(date)));
    }

    public int usage(long userId, LocalDate date) {
        return jdbcTemplate.queryForList(
                        "SELECT request_count FROM chat_daily_usage WHERE user_id = ? AND usage_date = ?",
                        Integer.class, userId, Date.valueOf(date))
                .stream().findFirst().orElse(0);
    }

    public void addUsage(long userId, LocalDate date, int delta) {
        jdbcTemplate.update(
                "UPDATE chat_daily_usage SET request_count = GREATEST(request_count + ?, 0)"
                        + " WHERE user_id = ? AND usage_date = ?",
                delta, userId, Date.valueOf(date));
    }

    public Optional<ChatTurnRecord> findTurnByKey(long userId, byte[] keyDigest) {
        return jdbcTemplate.query(
                        "SELECT " + TURN_COLUMNS + " FROM chat_turns WHERE user_id = ? AND key_digest = ?",
                        TURN_MAPPER, userId, keyDigest)
                .stream().findFirst();
    }

    public List<ChatTurnRecord> findInProgress(long userId) {
        return jdbcTemplate.query(
                "SELECT " + TURN_COLUMNS + " FROM chat_turns WHERE user_id = ? AND state = 'IN_PROGRESS'",
                TURN_MAPPER, userId);
    }

    public long insertTurn(long userId, Long conversationId, byte[] keyDigest, byte[] fingerprint, Instant now) {
        return insert(
                """
                INSERT INTO chat_turns (user_id, conversation_id, key_digest, request_fingerprint, state, created_at)
                VALUES (?, ?, ?, ?, 'IN_PROGRESS', ?)
                """,
                userId, conversationId, keyDigest, fingerprint, Timestamp.from(now));
    }

    public void deleteTurn(long turnId) {
        jdbcTemplate.update("DELETE FROM chat_turns WHERE id = ?", turnId);
    }

    public void failTurn(long turnId, String errorCode, Instant now) {
        jdbcTemplate.update(
                "UPDATE chat_turns SET state = 'FAILED', error_code = ?, completed_at = ?"
                        + " WHERE id = ? AND state = 'IN_PROGRESS'",
                errorCode, Timestamp.from(now), turnId);
    }

    public record CompletedTurn(
            String question, String answer, String places, String notices, String sources,
            int promptTokens, int completionTokens, long elapsedMillis) {
    }

    /** 처리 중이던 질문이 이미 지워졌으면(대화 삭제, 탈퇴) false. */
    public boolean completeTurn(long turnId, long conversationId, CompletedTurn turn, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE chat_turns
                SET state = 'SUCCEEDED', conversation_id = ?, question = ?, answer = ?, places = ?, notices = ?,
                    sources = ?, prompt_tokens = ?, completion_tokens = ?, elapsed_ms = ?, completed_at = ?
                WHERE id = ? AND state = 'IN_PROGRESS'
                """,
                conversationId, turn.question(), turn.answer(), turn.places(), turn.notices(), turn.sources(),
                turn.promptTokens(), turn.completionTokens(), turn.elapsedMillis(), Timestamp.from(now), turnId) > 0;
    }

    /**
     * 그 여행(null이면 "여행 없음")의 대화를 잠가 ID를 돌려준다. 없으면 만들고, 기한이 지났는데 아직 정리되지 않은 대화는
     * 지우고 새로 만든다. 동시에 불러도 유일성 제약과 행 잠금 때문에 대화는 하나다.
     */
    public long openConversation(long userId, Long tripId, String title, Instant now, Instant aliveAfter) {
        long scope = ChatConversationRecord.scopeOf(tripId);
        upsertConversation(userId, tripId, scope, title, now);
        long id = lockScope(userId, scope);
        if (!lockConversation(id, userId, aliveAfter)) {
            deleteConversation(id);
            upsertConversation(userId, tripId, scope, title, now);
            id = lockScope(userId, scope);
        }
        return id;
    }

    /** 이미 있으면 값을 바꾸지 않고 그 행을 잠그기만 한다. 먼저 조회하고 넣으면 간격 잠금끼리 교착할 수 있다. */
    private void upsertConversation(long userId, Long tripId, long scope, String title, Instant now) {
        jdbcTemplate.update(
                """
                INSERT INTO chat_conversations (user_id, trip_id, scope_trip_id, title, created_at, last_message_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE scope_trip_id = scope_trip_id
                """,
                userId, tripId, scope, title, Timestamp.from(now), Timestamp.from(now));
    }

    private long lockScope(long userId, long scope) {
        return Objects.requireNonNull(jdbcTemplate.queryForObject(
                "SELECT id FROM chat_conversations WHERE user_id = ? AND scope_trip_id = ? FOR UPDATE",
                Long.class, userId, scope));
    }

    /** 대화의 여행은 만들 때 정해지고 바뀌지 않는다. 대화가 지워졌으면 false. */
    public boolean touchConversation(long conversationId, long userId, Instant now) {
        return jdbcTemplate.update(
                "UPDATE chat_conversations SET last_message_at = ? WHERE id = ? AND user_id = ?",
                Timestamp.from(now), conversationId, userId) > 0;
    }

    /** aliveAfter 이전에 끝난 대화는 아직 지워지지 않았어도 없는 것으로 본다. */
    public Optional<ChatConversationRecord> findConversation(long conversationId, long userId, Instant aliveAfter) {
        return jdbcTemplate.query(
                        CONVERSATION_SELECT + " AND c.id = ? AND c.last_message_at > ?",
                        CONVERSATION_MAPPER, userId, conversationId, Timestamp.from(aliveAfter))
                .stream().findFirst();
    }

    /** 그 묶음(여행 ID 또는 {@link ChatConversationRecord#NO_TRIP})의 대화. */
    public Optional<ChatConversationRecord> findConversationInScope(long userId, long scope, Instant aliveAfter) {
        return listConversations(userId, scope, aliveAfter, null, 1).stream().findFirst();
    }

    /** scope가 null이면 묶음에 들지 않은 대화까지 모두. */
    public List<ChatConversationRecord> listConversations(
            long userId, Long scope, Instant aliveAfter, TimeIdCursor cursor, int limit) {
        List<Object> arguments = new ArrayList<>(List.of(userId, Timestamp.from(aliveAfter)));
        String after = "";
        if (scope != null) {
            after = " AND c.scope_trip_id = ?";
            arguments.add(scope);
        }
        if (cursor != null) {
            Timestamp at = Timestamp.from(cursor.at());
            after += " AND (c.last_message_at < ? OR (c.last_message_at = ? AND c.id < ?))";
            arguments.addAll(List.of(at, at, cursor.id()));
        }
        arguments.add(limit);
        return jdbcTemplate.query(
                CONVERSATION_SELECT + " AND c.last_message_at > ?" + after
                        + " ORDER BY c.last_message_at DESC, c.id DESC LIMIT ?",
                CONVERSATION_MAPPER, arguments.toArray());
    }

    /** 답한 질문만 최신순. 대화 소유권은 부르는 쪽이 먼저 확인한다. */
    public List<ChatTurnRecord> listTurns(long conversationId, TimeIdCursor cursor, int limit) {
        List<Object> arguments = new ArrayList<>(List.of(conversationId));
        String after = "";
        if (cursor != null) {
            Timestamp at = Timestamp.from(cursor.at());
            after = " AND (created_at < ? OR (created_at = ? AND id < ?))";
            arguments.addAll(List.of(at, at, cursor.id()));
        }
        arguments.add(limit);
        return jdbcTemplate.query(
                "SELECT " + TURN_COLUMNS + " FROM chat_turns WHERE conversation_id = ? AND state = 'SUCCEEDED'" + after
                        + " ORDER BY created_at DESC, id DESC LIMIT ?",
                TURN_MAPPER, arguments.toArray());
    }

    /** 대화를 잠근다. 답변 저장과 같은 순서(대화 → 질문)로 잠가 교착을 피한다. 없으면 false. */
    public boolean lockConversation(long conversationId, long userId, Instant aliveAfter) {
        return !jdbcTemplate.queryForList(
                "SELECT id FROM chat_conversations WHERE id = ? AND user_id = ? AND last_message_at > ? FOR UPDATE",
                Long.class, conversationId, userId, Timestamp.from(aliveAfter)).isEmpty();
    }

    public void lockConversations(long userId) {
        jdbcTemplate.queryForList(
                "SELECT id FROM chat_conversations WHERE user_id = ? ORDER BY id FOR UPDATE", Long.class, userId);
    }

    /**
     * 대화를 지운다. 질문, 답변, 추천 장소는 모두 지우고 키의 해시만 {@code DELETED}로 남긴다. 처리 중이던 답이 저장되거나
     * 같은 키로 다시 보낸 질문이 새 대화를 만드는 것을 막기 위해서다. 남은 기록은 보관 기간이 지나면 지운다.
     */
    public void deleteConversation(long conversationId) {
        deleteConversation(conversationId, CONVERSATION_DELETED);
    }

    /**
     * 여행을 지우는 트랜잭션에서 여행 행을 잠근 뒤 부른다(잠금 순서: 여행 → 대화 → 질문).
     * 여행을 만든 사람과 멤버의 그 여행 대화를 모두 지운다(결정 D48).
     */
    public void deleteTripConversations(long tripId) {
        jdbcTemplate.queryForList(
                        "SELECT id FROM chat_conversations WHERE trip_id = ? ORDER BY id FOR UPDATE",
                        Long.class, tripId)
                .forEach(id -> deleteConversation(id, TRIP_DELETED));
    }

    /** 여행에서 나가거나 내보내진 멤버의 그 여행 대화만 지운다(결정 D48). 그 사람에게 여행이 없어진 것과 같게 닫는다. */
    public void deleteUserTripConversations(long userId, long tripId) {
        jdbcTemplate.queryForList(
                        "SELECT id FROM chat_conversations WHERE trip_id = ? AND user_id = ? ORDER BY id FOR UPDATE",
                        Long.class, tripId, userId)
                .forEach(id -> deleteConversation(id, TRIP_DELETED));
    }

    private void deleteConversation(long conversationId, String errorCode) {
        jdbcTemplate.update(ERASE_TURNS + " WHERE conversation_id = ?", errorCode, conversationId);
        jdbcTemplate.update("DELETE FROM chat_conversations WHERE id = ?", conversationId);
    }

    /** 아직 대화가 없는 첫 질문까지 포함해 사용자의 모든 질문과 대화를 {@link #deleteConversation}처럼 지운다. */
    public void deleteAllConversations(long userId) {
        jdbcTemplate.update(ERASE_TURNS + " WHERE user_id = ?", CONVERSATION_DELETED, userId);
        jdbcTemplate.update("DELETE FROM chat_conversations WHERE user_id = ?", userId);
    }

    public int deleteExpiredConversations(Instant cutoff, int limit) {
        return jdbcTemplate.update(
                "DELETE FROM chat_conversations WHERE last_message_at <= ? ORDER BY last_message_at LIMIT ?",
                Timestamp.from(cutoff), limit);
    }

    /** 합치기(V15) 전 기록. 원래 대화의 보관 기간이 지나면 되돌릴 일이 없다. */
    public int deleteExpiredMergeRecords(Instant cutoff, int limit) {
        return jdbcTemplate.update(
                "DELETE FROM chat_merge_conversations WHERE last_message_at <= ? ORDER BY last_message_at LIMIT ?",
                Timestamp.from(cutoff), limit);
    }

    /** 본문이 없는 기록(실패, 지운 대화의 키)을 지운다. */
    public int deleteOldTurnsWithoutAnswer(Instant cutoff, int limit) {
        return jdbcTemplate.update(
                "DELETE FROM chat_turns WHERE created_at <= ? AND state <> 'SUCCEEDED' ORDER BY created_at LIMIT ?",
                Timestamp.from(cutoff), limit);
    }

    public void deleteUsageBefore(LocalDate date) {
        jdbcTemplate.update("DELETE FROM chat_daily_usage WHERE usage_date < ?", Date.valueOf(date));
    }

    private long insert(String sql, Object... arguments) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < arguments.length; i++) {
                statement.setObject(i + 1, arguments[i]);
            }
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
}
