package com.ssafy.planner.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V23(튜토리얼 완료 시각, 결정 D49)을 V22까지 사용자가 있는 임시 스키마에 적용하고 이전 이미지의 가입, 로그인 SQL을 확인한다. */
@SpringBootTest
class TutorialMigrationTest {
    private static final String OLD_COLUMNS = "id, login_id, password_hash, nickname, created_at, updated_at";

    @Autowired
    private Environment environment;

    private final String schema = "it_v23_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void createSchema() {
        String url = environment.getRequiredProperty("spring.datasource.url")
                .replaceFirst("^(jdbc:mysql://[^/]+/)[^?]*", "$1" + schema);
        if (!url.contains("createDatabaseIfNotExist")) {
            url += (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true";
        }
        dataSource = new DriverManagerDataSource(url,
                environment.getRequiredProperty("spring.datasource.username"),
                environment.getRequiredProperty("spring.datasource.password"));
        jdbc = new JdbcTemplate(dataSource);
        migrate("22");
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("DROP DATABASE IF EXISTS " + schema);
    }

    @Test
    void existingUsersAreCompletedAndNothingElseChanges() {
        previousRegister("old-1");
        previousRegister("old-2");
        List<Map<String, Object>> before = jdbc.queryForList("SELECT " + OLD_COLUMNS + " FROM users ORDER BY id");

        migrate("23");

        assertEquals(before, jdbc.queryForList("SELECT " + OLD_COLUMNS + " FROM users ORDER BY id"));
        assertEquals(0, count("tutorial_completed_at IS NULL"));
        // UTC로 채운다(세션 시간대와 관계없이).
        assertEquals(2, count("ABS(TIMESTAMPDIFF(SECOND, tutorial_completed_at, UTC_TIMESTAMP())) < 300"));
    }

    @Test
    void previousImageCanRegisterAndLoginAfterV23() {
        migrate("23");

        previousRegister("new");

        assertEquals(1, jdbc.queryForList(
                "SELECT id, login_id, password_hash, nickname FROM users WHERE login_id = ?", "new").size());
        // 이전 이미지로 가입한 사람은 새 이미지로 돌아온 뒤 튜토리얼을 한 번 본다.
        assertEquals(1, count("tutorial_completed_at IS NULL"));
    }

    /** V22까지의 이미지가 쓰는 가입 INSERT(AuthRepository.createUser). */
    private void previousRegister(String loginId) {
        jdbc.update("INSERT INTO users (login_id, password_hash, nickname, created_at, updated_at)"
                + " VALUES (?, 'x', 'n', '2026-01-02 03:04:05', '2026-01-03 03:04:05')", loginId);
    }

    private int count(String condition) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE " + condition, Integer.class);
    }

    private void migrate(String target) {
        Flyway.configure().dataSource(dataSource).target(target).load().migrate();
    }
}
