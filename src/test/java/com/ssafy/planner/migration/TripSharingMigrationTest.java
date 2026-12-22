package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * V19~V22(여행 공유, 결정 D48)를 V18까지 데이터가 있는 임시 스키마에 적용하고, 이전 이미지(V18까지 아는 코드)의 SQL이
 * 새 스키마에서 그대로 동작하는지 확인한다. 이전 이미지의 SQL은 이 변경 직전 코드에서 그대로 옮겼다.
 */
@SpringBootTest
class TripSharingMigrationTest {
    /** 이전 이미지의 회원 탈퇴 삭제 순서(AccountWithdrawalRepository). 매개변수는 사용자 ID 하나. */
    private static final List<String> PREVIOUS_WITHDRAWAL = List.of(
            "DELETE d FROM notification_deliveries d JOIN notifications n ON n.id = d.notification_id WHERE n.user_id = ?",
            "DELETE FROM push_subscriptions WHERE user_id = ?",
            "DELETE FROM notifications WHERE user_id = ?",
            "DELETE FROM notification_preferences WHERE user_id = ?",
            "DELETE FROM receipts WHERE user_id = ?",
            "DELETE s FROM ai_summaries s JOIN reports r ON r.id = s.report_id JOIN trips t ON t.id = r.trip_id"
                    + " WHERE t.user_id = ?",
            "DELETE r FROM reports r JOIN trips t ON t.id = r.trip_id WHERE t.user_id = ?",
            "DELETE e FROM expenses e JOIN trips t ON t.id = e.trip_id WHERE t.user_id = ?",
            "DELETE b FROM trip_common_budgets b JOIN trips t ON t.id = b.trip_id WHERE t.user_id = ?",
            "DELETE p FROM trip_places p JOIN trips t ON t.id = p.trip_id WHERE t.user_id = ?",
            "DELETE FROM chat_turns WHERE user_id = ?",
            "DELETE FROM chat_conversations WHERE user_id = ?",
            "DELETE FROM chat_daily_usage WHERE user_id = ?",
            "DELETE FROM trips WHERE user_id = ?",
            "DELETE FROM idempotency_operations WHERE user_id = ?",
            "UPDATE refresh_sessions SET replaced_by_id = NULL WHERE user_id = ?",
            "DELETE FROM refresh_sessions WHERE user_id = ?",
            "DELETE FROM users WHERE id = ?");

    /** 이전 이미지의 INSERT 문(ExpenseRepository, NotificationRepository, ReceiptRepository). */
    private static final String PREVIOUS_EXPENSE_INSERT = """
            INSERT INTO expenses
                (trip_id, trip_place_id, place_name, merchant_name, category, amount, spent_on, memo, created_at, updated_at)
            VALUES (?, NULL, NULL, NULL, 'food', 1000, CURDATE(), '', NOW(), NOW())
            """;
    private static final String PREVIOUS_NOTIFICATION_INSERT = """
            INSERT INTO notifications
                (user_id, trip_id, report_id, type, dedupe_key, title, body, payload_version, payload, created_at)
            VALUES (?, ?, NULL, 'DAILY_REPORT', ?, 't', 'b', 1, '{}', NOW(3))
            """;
    private static final String PREVIOUS_RECEIPT_INSERT = """
            INSERT INTO receipts
                (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status, uploaded_at,
                 image_expires_at)
            VALUES (?, ?, ?, 'image/png', 1, ?, 'UPLOADED', NOW(3), NULL)
            """;

    @Autowired
    private Environment environment;

    private final String schema = "it_v22_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void createSchema() {
        String url = environment.getRequiredProperty("spring.datasource.url")
                .replaceFirst("^(jdbc:mysql://[^/]+/)[^?]*", "$1" + schema);
        url += (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true";
        dataSource = new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        jdbc = new JdbcTemplate(dataSource);
        migrate("18");
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void keepsExistingDataAndAddsOnlyNewStructures() {
        long owner = user("owner");
        long trip = trip(owner);
        long expense = previousExpense(trip);
        jdbc.update(PREVIOUS_RECEIPT_INSERT, owner, trip, "receipts/a.png", new byte[32]);
        jdbc.update(PREVIOUS_NOTIFICATION_INSERT, owner, trip, "trip:" + trip + ":daily-report:2027-01-10");
        List<Map<String, Object>> expensesBefore = jdbc.queryForList("SELECT id, trip_id, amount, version FROM expenses");
        List<Map<String, Object>> notificationsBefore = jdbc.queryForList("SELECT id, user_id, dedupe_key FROM notifications");

        migrate("22");

        assertEquals(expensesBefore, jdbc.queryForList("SELECT id, trip_id, amount, version FROM expenses"));
        assertEquals(notificationsBefore, jdbc.queryForList("SELECT id, user_id, dedupe_key FROM notifications"));
        // 이 기능 전에 만든 지출은 "알 수 없음"
        assertEquals(List.of(Map.of("recorded_by_tracked", false)), jdbc.queryForList(
                        "SELECT recorded_by_tracked FROM expenses WHERE id = ? AND recorded_by_user_id IS NULL", expense)
                .stream().map(row -> Map.of("recorded_by_tracked", Boolean.TRUE.equals(row.get("recorded_by_tracked"))))
                .toList());
        assertEquals(0, count("trip_members"));
        assertEquals(0, count("trip_invitations"));
        assertEquals(List.of("fk_notifications_report_trip", "fk_notifications_trip", "fk_notifications_user"),
                foreignKeys("notifications"));
        assertEquals(List.of("fk_receipts_expense_trip", "fk_receipts_trip"), foreignKeys("receipts"));
    }

    @Test
    void membersCanOwnReceiptsAndNotificationsOnSomeoneElsesTrip() {
        migrate("22");
        long owner = user("owner");
        long member = user("member");
        long trip = trip(owner);
        jdbc.update("INSERT INTO trip_members (trip_id, user_id, joined_at) VALUES (?, ?, NOW(3))", trip, member);
        String key = "trip:" + trip + ":daily-report:2027-01-10";

        jdbc.update(PREVIOUS_NOTIFICATION_INSERT, owner, trip, key);
        jdbc.update(PREVIOUS_NOTIFICATION_INSERT, member, trip, key);
        jdbc.update(PREVIOUS_RECEIPT_INSERT, member, trip, "receipts/m.png", new byte[32]);

        // 같은 사람에게 같은 키는 한 번뿐(이전 이미지가 기대하는 DuplicateKeyException)
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(PREVIOUS_NOTIFICATION_INSERT, member, trip, key));
        assertEquals(2, count("notifications"));
        // 대기 중 앱 초대는 같은 사람에게 하나뿐
        long invitee = user("invitee");
        invite(trip, owner, invitee);
        assertThrows(DuplicateKeyException.class, () -> invite(trip, owner, invitee));
        jdbc.update("UPDATE trip_invitations SET status = 'DECLINED', pending_invitee_user_id = NULL");
        invite(trip, owner, invitee);
    }

    @Test
    void previousImageQueriesStillWork() {
        migrate("22");
        long owner = user("owner");
        long member = user("member");
        long trip = trip(owner);
        jdbc.update("INSERT INTO trip_members (trip_id, user_id, joined_at) VALUES (?, ?, NOW(3))", trip, member);

        // 만든 사람 기준 조회와 쓰기는 그대로, 멤버는 이전 이미지에서 여행을 못 본다(404).
        assertEquals(1, jdbc.queryForList("SELECT id FROM trips WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                trip, owner).size());
        assertEquals(0, jdbc.queryForList("SELECT id FROM trips WHERE id = ? AND user_id = ? AND deleted_at IS NULL",
                trip, member).size());
        long expense = previousExpense(trip);
        assertEquals(Boolean.FALSE, jdbc.queryForObject(
                "SELECT recorded_by_tracked FROM expenses WHERE id = ?", Boolean.class, expense));
        jdbc.update(PREVIOUS_RECEIPT_INSERT, owner, trip, "receipts/o.png", new byte[32]);
        jdbc.update(PREVIOUS_NOTIFICATION_INSERT, owner, trip, "trip:" + trip + ":daily-target:2027-01-10");
        assertThrows(DuplicateKeyException.class, () ->
                jdbc.update(PREVIOUS_NOTIFICATION_INSERT, owner, trip, "trip:" + trip + ":daily-target:2027-01-10"));
    }

    @Test
    void previousImageWithdrawalWorksForMembersAndForOwnersWithoutMemberRows() {
        migrate("22");
        long owner = user("owner");
        long member = user("member");
        long trip = trip(owner);
        jdbc.update("INSERT INTO trip_members (trip_id, user_id, joined_at) VALUES (?, ?, NOW(3))", trip, member);
        invite(trip, owner, user("invitee"));
        long expense = previousExpense(trip);
        jdbc.update("UPDATE expenses SET recorded_by_user_id = ?, recorded_by_tracked = TRUE WHERE id = ?",
                member, expense);

        // 멤버의 탈퇴: 멤버 자격은 CASCADE, 기록한 지출은 남고 "탈퇴한 사용자"(SET NULL)
        previousWithdrawal(member);
        assertEquals(0, count("trip_members"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE id = ? AND recorded_by_tracked = TRUE"
                + " AND recorded_by_user_id IS NULL", Integer.class, expense));

        // 만든 사람의 탈퇴: 초대와 멤버 행은 CASCADE로 함께 지워진다.
        jdbc.update("INSERT INTO trip_members (trip_id, user_id, joined_at) VALUES (?, ?, NOW(3))", trip, user("m2"));
        previousWithdrawal(owner);
        assertEquals(0, count("trips"));
        assertEquals(0, count("trip_members"));
        assertEquals(0, count("trip_invitations"));
    }

    /** 문서화한 제약: 이전 이미지는 멤버가 만든 영수증·알림이 있는 여행의 만든 사람 탈퇴를 처리하지 못한다(FK). */
    @Test
    void previousImageCannotWithdrawOwnerWhenMembersLeftRowsOnTheTrip() {
        migrate("22");
        long owner = user("owner");
        long member = user("member");
        long trip = trip(owner);
        jdbc.update("INSERT INTO trip_members (trip_id, user_id, joined_at) VALUES (?, ?, NOW(3))", trip, member);
        jdbc.update(PREVIOUS_RECEIPT_INSERT, member, trip, "receipts/m.png", new byte[32]);

        assertThrows(DataIntegrityViolationException.class, () -> previousWithdrawal(owner));
    }

    private void previousWithdrawal(long userId) {
        new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource))
                .executeWithoutResult(status -> PREVIOUS_WITHDRAWAL.forEach(sql -> jdbc.update(sql, userId)));
    }

    private void invite(long trip, long inviter, long invitee) {
        jdbc.update("""
                INSERT INTO trip_invitations (trip_id, inviter_user_id, channel, invitee_user_id, pending_invitee_user_id,
                                              status, expires_at, created_at)
                VALUES (?, ?, 'USER', ?, ?, 'PENDING', NOW(3) + INTERVAL 7 DAY, NOW(3))
                """, trip, inviter, invitee, invitee);
    }

    private long user(String name) {
        String loginId = name + "-" + UUID.randomUUID();
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES (?, 'x', ?, NOW(), NOW())", loginId, name);
        return jdbc.queryForObject("SELECT id FROM users WHERE login_id = ?", Long.class, loginId);
    }

    private long trip(long owner) {
        String name = "t-" + UUID.randomUUID();
        jdbc.update("INSERT INTO trips (user_id, name, start_date, end_date, budget, created_at, updated_at)"
                + " VALUES (?, ?, '2027-01-10', '2027-01-12', 1000, NOW(), NOW())", owner, name);
        return jdbc.queryForObject("SELECT id FROM trips WHERE name = ?", Long.class, name);
    }

    private long previousExpense(long trip) {
        jdbc.update(PREVIOUS_EXPENSE_INSERT, trip);
        return jdbc.queryForObject("SELECT MAX(id) FROM expenses", Long.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private List<String> foreignKeys(String table) {
        return jdbc.queryForList("SELECT constraint_name FROM information_schema.referential_constraints"
                + " WHERE constraint_schema = ? AND table_name = ? ORDER BY constraint_name", String.class, schema, table)
                .stream().map(String::toLowerCase).sorted().toList();
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).target(target).load().migrate();
    }
}
