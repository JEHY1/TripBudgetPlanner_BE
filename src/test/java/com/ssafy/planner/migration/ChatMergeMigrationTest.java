package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** V14, V15(여행마다 대화 하나, 결정 D43)를 V13까지 데이터가 있는 임시 스키마에 적용하고 되돌린다. */
@SpringBootTest
class ChatMergeMigrationTest {
    private static final Resource MERGE = new ClassPathResource("db/migration/V15__merge_chat_conversations.sql");
    private static final Resource ROLLBACK = new FileSystemResource("deploy/rollback-chat-merge.sql");
    private static final String CONVERSATIONS =
            "SELECT id, user_id, trip_id, title, created_at, last_message_at FROM chat_conversations ORDER BY id";
    private static final String LINKS = "SELECT id, conversation_id FROM chat_turns ORDER BY id";

    @Autowired
    private Environment environment;

    private final String schema = "it_v15_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private long user;
    private long other;
    private long tripA;
    private long tripB;
    private long deletedTrip;

    @BeforeEach
    void createSchema() {
        String url = environment.getRequiredProperty("spring.datasource.url")
                .replaceFirst("^(jdbc:mysql://[^/]+/)[^?]*", "$1" + schema);
        url += (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true";
        dataSource = new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        jdbc = new JdbcTemplate(dataSource);
        migrate("13");
        user = user("u");
        other = user("o");
        tripA = trip(user, false);
        tripB = trip(user, false);
        deletedTrip = trip(user, true);
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void mergesConversationsOfTheSameTripInQuestionOrder() {
        // 두 대화의 질문이 시간상 번갈아 있다. 가장 최근에 쓴 대화를 남긴다.
        long recent = conversation(user, tripA, "먼저 만든 대화", 50, 1);
        long older = conversation(user, tripA, "나중에 만든 대화", 40, 20);
        long q1 = turn(user, recent, 50);
        long q4 = turn(user, recent, 1);
        long q2 = turn(user, older, 40);
        long q3 = turn(user, older, 20);
        long failed = turn(user, older, 30);
        jdbc.update("UPDATE chat_turns SET state = 'FAILED', error_code = 'CHAT_TIMEOUT' WHERE id = ?", failed);
        long none1 = conversation(user, null, "없음 1", 30, 30);
        long none2 = conversation(user, null, "없음 2", 10, 10);
        long single = conversation(user, tripB, "하나뿐", 5, 5);
        long others = conversation(other, null, "남의 대화", 3, 3);

        migrate("15");

        assertEquals(List.of(recent, none2, single, others), ids("SELECT id FROM chat_conversations ORDER BY id"));
        assertEquals(List.of(q1, q2, q3, q4), ids("SELECT id FROM chat_turns WHERE conversation_id = " + recent
                + " AND state = 'SUCCEEDED' ORDER BY created_at, id"));
        assertEquals(recent, jdbc.queryForObject(
                "SELECT conversation_id FROM chat_turns WHERE id = ?", Long.class, failed));
        assertEquals(Map.of("title", "먼저 만든 대화", "scope_trip_id", tripA), jdbc.queryForMap(
                "SELECT title, scope_trip_id FROM chat_conversations WHERE id = ?", recent));
        assertEquals("없음 1", title(none2));
        assertEquals(now.minus(Duration.ofHours(30)), jdbc.queryForObject(
                "SELECT created_at FROM chat_conversations WHERE id = ?", Timestamp.class, none2).toInstant());
        assertEquals(List.of(0L, 0L), ids("SELECT scope_trip_id FROM chat_conversations WHERE trip_id IS NULL"));
        assertEquals(List.of(recent, older, none1, none2),
                ids("SELECT conversation_id FROM chat_merge_conversations ORDER BY conversation_id"));
        assertEquals(5, count("chat_merge_turns"));
    }

    @Test
    void leavesDeletedTripsAndExpiredConversationsAlone() {
        long deleted1 = conversation(user, deletedTrip, "삭제된 여행 1", 9, 9);
        long deleted2 = conversation(user, deletedTrip, "삭제된 여행 2", 8, 8);
        long expired = conversation(user, tripA, "만료", 24 * 40, 24 * 30 + 1);
        long alive = conversation(user, tripA, "최근", 24 * 30 - 1, 24 * 30 - 1);

        migrate("15");

        assertEquals(List.of(deleted1, deleted2, expired),
                ids("SELECT id FROM chat_conversations WHERE scope_trip_id IS NULL ORDER BY id"));
        assertEquals("최근", title(alive));
        assertEquals(0, count("chat_merge_conversations"));
    }

    /** 이전 이미지는 새 컬럼을 모른다. 같은 여행의 대화를 또 만들어도 제약에 걸리지 않고, 새 이미지는 하나만 만든다. */
    @Test
    void thePreviousImageKeepsWorkingOnTheNewSchema() {
        conversation(user, tripA, "합친 대화", 3, 3);
        migrate("15");

        conversation(user, tripA, "이전 이미지 1", 2, 2);
        conversation(user, tripA, "이전 이미지 2", 1, 1);

        assertEquals(3, count("chat_conversations"));
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(
                "INSERT INTO chat_conversations (user_id, trip_id, scope_trip_id, title, created_at, last_message_at)"
                        + " VALUES (?, ?, ?, 'x', NOW(), NOW())", user, tripA, tripA));
    }

    /** 되돌린 동안 이전 이미지가 새 대화를 만들고, 이어 물으며 trip_id를 덮어쓰고, 여행을 지운 뒤 다시 배포한다. */
    @Test
    void mergingAgainRepairsWhatThePreviousImageDid() {
        long a1 = conversation(user, tripA, "A 1", 50, 50);
        long a2 = conversation(user, tripA, "A 2", 40, 40);
        long b = conversation(user, tripB, "B", 30, 30);
        long a1Turn = turn(user, a1, 50);
        long a2Turn = turn(user, a2, 40);
        long bTurn = turn(user, b, 30);
        long thirdTrip = trip(user, false);
        long third = conversation(user, thirdTrip, "곧 지울 여행", 6, 6);
        migrate("15");

        // A의 대화를 B로 이어 물어 scope는 A, trip_id는 B가 됐다. A에는 새 대화를 만들었다.
        jdbc.update("UPDATE chat_conversations SET trip_id = ?, last_message_at = ? WHERE id = ?", tripB, at(2), a2);
        long newA = conversation(user, tripA, "새 A", 1, 1);
        long newTurn = turn(user, a2, 2);
        jdbc.update("UPDATE trips SET deleted_at = NOW() WHERE id = ?", thirdTrip);
        run(MERGE);

        assertEquals(List.of(a2, third, newA), ids("SELECT id FROM chat_conversations ORDER BY id"));
        assertEquals(List.of(tripB), ids("SELECT scope_trip_id FROM chat_conversations WHERE id = " + a2));
        assertEquals(List.of(tripA), ids("SELECT scope_trip_id FROM chat_conversations WHERE id = " + newA));
        assertEquals(List.of(third), ids("SELECT id FROM chat_conversations WHERE scope_trip_id IS NULL"));
        assertEquals(List.of(a1Turn, a2Turn, bTurn, newTurn),
                ids("SELECT id FROM chat_turns WHERE conversation_id = " + a2 + " ORDER BY created_at, id"));
        assertEquals("A 1", title(a2));

        // 남아 있던 대화가 다시 다른 대화로 합쳐져도 처음 기록이 사라지지 않는다.
        long newest = conversation(user, tripB, "새 B", 0, 0);
        run(MERGE);
        run(MERGE);
        assertEquals(List.of(third, newA, newest), ids("SELECT id FROM chat_conversations ORDER BY id"));
        assertEquals(List.of(newest), ids("SELECT DISTINCT conversation_id FROM chat_turns"));
        assertEquals(List.of(a1, a2, b, newest),
                ids("SELECT conversation_id FROM chat_merge_conversations ORDER BY conversation_id"));
        assertEquals(List.of(newest), ids("SELECT DISTINCT merged_into_id FROM chat_merge_conversations"));
    }

    @Test
    void rollbackScriptRestoresTheOriginalConversations() {
        for (int i = 0; i < 3; i++) {
            turn(user, conversation(user, tripA, "A " + i, 20 - i, 10 - i), 20 - i);
            turn(user, conversation(user, null, "없음 " + i, 20 - i, 10 - i), 20 - i);
        }
        List<Map<String, Object>> conversations = jdbc.queryForList(CONVERSATIONS);
        List<Map<String, Object>> links = jdbc.queryForList(LINKS);
        migrate("15");
        assertEquals(2, count("chat_conversations"));

        run(ROLLBACK);

        assertEquals(conversations, jdbc.queryForList(CONVERSATIONS));
        assertEquals(links, jdbc.queryForList(LINKS));
        assertEquals(0, count("chat_merge_turns"));
        run(MERGE);
        assertEquals(2, count("chat_conversations"));
    }

    @Test
    void mergeRecordsDisappearWithTheConversation() {
        turn(user, conversation(user, tripA, "1", 2, 2), 2);
        long target = conversation(user, tripA, "2", 1, 1);
        migrate("15");
        assertEquals(2, count("chat_merge_conversations"));

        jdbc.update("DELETE FROM chat_conversations WHERE id = ?", target);

        assertEquals(0, count("chat_merge_conversations"));
        assertEquals(0, count("chat_merge_turns"));
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target(target).load().migrate();
    }

    private void run(Resource script) {
        new ResourceDatabasePopulator(false, false, "UTF-8", script).execute(dataSource);
    }

    private Timestamp at(int hoursAgo) {
        return Timestamp.from(now.minus(Duration.ofHours(hoursAgo)));
    }

    private long user(String loginId) {
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES (?, 'x', 'u', NOW(), NOW())", loginId);
        return lastId("users");
    }

    private long trip(long owner, boolean deleted) {
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, created_at, updated_at, deleted_at)"
                + " VALUES (?, 't', '2026-12-01', '2026-12-02', NOW(), NOW(), " + (deleted ? "NOW()" : "NULL") + ")", owner);
        return lastId("trips");
    }

    /** V13의 INSERT와 같다(이전 이미지도 이렇게 넣는다). */
    private long conversation(long owner, Long tripId, String title, int createdHoursAgo, int lastHoursAgo) {
        jdbc.update("INSERT INTO chat_conversations (user_id, trip_id, title, created_at, last_message_at)"
                + " VALUES (?, ?, ?, ?, ?)", owner, tripId, title, at(createdHoursAgo), at(lastHoursAgo));
        return lastId("chat_conversations");
    }

    private long turn(long owner, long conversationId, int hoursAgo) {
        jdbc.update("INSERT INTO chat_turns (user_id, conversation_id, key_digest, request_fingerprint, state, created_at)"
                + " VALUES (?, ?, UNHEX(SHA2(UUID(), 256)), UNHEX(SHA2('x', 256)), 'SUCCEEDED', ?)",
                owner, conversationId, at(hoursAgo));
        return lastId("chat_turns");
    }

    private long lastId(String table) {
        return jdbc.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
    }

    private String title(long id) {
        return jdbc.queryForObject("SELECT title FROM chat_conversations WHERE id = ?", String.class, id);
    }

    private List<Long> ids(String sql) {
        return jdbc.queryForList(sql, Long.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
