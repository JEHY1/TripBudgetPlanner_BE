package com.ssafy.planner.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import javax.sql.DataSource;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * local 프로필 적용(설정값, CORS 허용 origin)과 local 시드 동작을 확인한다.
 * 컨텍스트 시작 시 시드가 DB에 남지 않도록 자동 시드는 끄고, 시드는 롤백되는 트랜잭션 안에서 직접 실행한다.
 */
@SpringBootTest(properties = "ssafy.local-seed.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("local")
class LocalProfileConfigurationTest {
    @Autowired
    private Environment environment;

    @Autowired
    private AuthProperties authProperties;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void requireProfileDefaults() {
        // 개발자가 .env/환경변수로 값을 덮어썼다면 local 기본값 검증은 의미가 없다.
        assumeTrue(environment.getProperty("AUTH_ALLOWED_ORIGINS") == null, "AUTH_ALLOWED_ORIGINS overridden");
        assumeTrue(environment.getProperty("REFRESH_COOKIE_SECURE") == null, "REFRESH_COOKIE_SECURE overridden");
    }

    @Test
    void localProfileIsActiveWithLocalDefaults() {
        assertThat(Arrays.asList(environment.getActiveProfiles())).contains("local");
        assertThat(authProperties.getAllowedOrigins())
                .containsExactlyInAnyOrder("http://localhost:5173", "http://127.0.0.1:5173");
        assertThat(authProperties.isRefreshCookieSecure()).isFalse();
    }

    @Test
    void preflightFromBothLocalFrontendOriginsIsAllowed() throws Exception {
        for (String origin : new String[] {"http://localhost:5173", "http://127.0.0.1:5173"}) {
            mockMvc.perform(options("/api/v1/trips")
                            .header(HttpHeaders.ORIGIN, origin)
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                            .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,if-match,idempotency-key"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                    .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
        }
    }

    @Test
    void exposedHeadersAreKept() throws Exception {
        mockMvc.perform(get("/api/v1/regions").header(HttpHeaders.ORIGIN, "http://127.0.0.1:5173"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://127.0.0.1:5173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, Matchers.allOf(
                        Matchers.containsString("ETag"),
                        Matchers.containsString("Location"),
                        Matchers.containsString("Retry-After"),
                        Matchers.containsString("Idempotency-Replayed"))));
    }

    @Test
    void otherOriginIsStillRejected() throws Exception {
        mockMvc.perform(options("/api/v1/trips")
                        .header(HttpHeaders.ORIGIN, "http://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    @Transactional
    void localSeedInsertsOnlyWhenEmptyAndSkipsOnRerun() {
        LocalSeedDataLoader loader = new LocalSeedDataLoader(dataSource, jdbcTemplate);
        long before = countAttractions();

        boolean applied = loader.seedIfEmpty();

        if (before == 0) {
            assertThat(applied).isTrue();
            assertThat(countAttractions()).isEqualTo(6);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM place_types WHERE code IN ('12', '14', '32', '39')", Long.class))
                    .isEqualTo(4);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM attractions WHERE external_content_id LIKE 'LOCAL-SEED-%'"
                            + " AND place_type_id IS NOT NULL", Long.class))
                    .isEqualTo(6);
        } else {
            assertThat(applied).isFalse();
        }
        long afterFirst = countAttractions();

        assertThat(loader.seedIfEmpty()).isFalse();
        assertThat(countAttractions()).isEqualTo(afterFirst);
    }

    private long countAttractions() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM attractions", Long.class);
    }
}
