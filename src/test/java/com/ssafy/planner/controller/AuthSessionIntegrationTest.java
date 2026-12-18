package com.ssafy.planner.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ssafy.planner.repository.AuthRepository;
import com.ssafy.planner.security.SecretDigests;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 로그인 한도(결정 D25), 로그아웃한 세션의 토큰 거절(D27), 개인 데이터 응답의 캐시 금지를 실제 HTTP 흐름으로 확인한다. */
@TestPropertySource(properties = {
    "ssafy.auth.allowed-origins=https://app.example.com",
    "ssafy.auth.login-max-attempts=3",
    "ssafy.auth.login-ip-max-attempts=7",
    "ssafy.auth.trusted-proxies=10.250.0.0/16"
})
class AuthSessionIntegrationTest extends ApiIntegrationTestSupport {
    private static final String PASSWORD = "correct-password";
    private static final String PROXY = "10.250.0.9";

    @Autowired
    private AuthRepository authRepository;

    @Autowired
    private SecretDigests digests;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private final List<byte[]> bucketKeys = new ArrayList<>();
    private String loginId;
    private String otherLoginId;
    private String ip;

    @BeforeEach
    void setPasswords() {
        String hash = passwordEncoder.encode(PASSWORD);
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id IN (?, ?)", hash, userId, otherUserId);
        loginId = loginIdOf(userId);
        otherLoginId = loginIdOf(otherUserId);
        ip = randomIp();
    }

    @AfterEach
    void deleteBuckets() {
        bucketKeys.forEach(key -> jdbcTemplate.update("DELETE FROM auth_login_rate_limits WHERE scope_hash = ?", key));
    }

    @Test
    void loginIdLimitDoesNotBlockOtherUsersOnSameIp() throws Exception {
        for (int i = 0; i < 3; i++) {
            login(loginId, "wrong-password", ip).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        // 막힌 뒤에 계속 시도해도 IP 한도(7)를 더 쓰지 않는다.
        for (int i = 0; i < 6; i++) {
            login(loginId, PASSWORD, ip).andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                    .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        }
        assertEquals(3, attempts("address", ip));
        login(otherLoginId, PASSWORD, ip).andExpect(status().isOk());
        // 다른 IP에서도 같은 아이디는 막혀 있다.
        login(loginId, PASSWORD, randomIp()).andExpect(status().isTooManyRequests());
    }

    @Test
    void loginIdLimitCoversSpellingsTheDatabaseTreatsAsSameAccount() throws Exception {
        String fullWidth = loginId.replace('i', '\uFF49').replace('t', '\uFF54');
        String accented = loginId.replaceFirst("i", "\u00ED");
        login(loginId.toUpperCase(), PASSWORD, ip).andExpect(status().isOk());
        login(accented, PASSWORD, ip).andExpect(status().isOk());
        login(loginId.toUpperCase(), "wrong-password", ip).andExpect(status().isUnauthorized());
        login(fullWidth, "wrong-password", ip).andExpect(status().isUnauthorized());
        login(accented, "wrong-password", ip).andExpect(status().isUnauthorized());
        login(loginId, PASSWORD, ip).andExpect(status().isTooManyRequests());
    }

    @Test
    void ipLimitBlocksRotatingLoginIdsAndSuccessDoesNotResetIt() throws Exception {
        for (int i = 0; i < 7; i++) {
            login("it-missing-" + UUID.randomUUID(), "wrong-password", ip).andExpect(status().isUnauthorized());
            if (i == 3) {
                login(otherLoginId, PASSWORD, ip).andExpect(status().isOk());
            }
        }
        login(loginId, PASSWORD, ip).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        login(loginId, PASSWORD, randomIp()).andExpect(status().isOk());
    }

    @Test
    void existingAndMissingLoginIdsGetTheSameResponses() throws Exception {
        String missing = "it-missing-" + UUID.randomUUID();
        String missingIp = randomIp();
        for (int i = 0; i < 4; i++) {
            MockHttpServletResponse known = login(loginId, "wrong-password", ip).andReturn().getResponse();
            MockHttpServletResponse unknown = login(missing, "wrong-password", missingIp).andReturn().getResponse();
            assertEquals(i < 3 ? 401 : 429, known.getStatus());
            assertEquals(known.getStatus(), unknown.getStatus());
            assertEquals(withoutTraceId(known), withoutTraceId(unknown));
            assertEquals(known.getHeaderNames(), unknown.getHeaderNames());
        }
    }

    @Test
    void concurrentFailuresFromOneIpAreAllCountedWithoutErrors() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(5)) {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                String id = "it-missing-" + UUID.randomUUID();
                trackLogin(id);
                calls.add(() -> mockMvc.perform(loginRequest(id, "wrong-password", ip))
                        .andReturn().getResponse().getStatus());
            }
            bucketKeys.add(digests.rateLimitScopeHash("address", ip));
            for (Future<Integer> result : executor.invokeAll(calls)) {
                assertEquals(401, result.get());
            }
        }
        assertEquals(5, attempts("address", ip));
    }

    @Test
    void forwardedForIsIgnoredUnlessPeerIsTrustedProxy() throws Exception {
        // 신뢰하지 않은 상대가 보낸 헤더로는 IP를 바꿔 한도를 피할 수 없다.
        for (int i = 0; i < 7; i++) {
            String spoofed = randomIp();
            mockMvc.perform(track(loginRequest("it-missing-" + UUID.randomUUID(), "wrong-password", ip), ip)
                            .header("X-Forwarded-For", spoofed))
                    .andExpect(status().isUnauthorized());
            assertEquals(0, attempts("address", spoofed));
        }
        mockMvc.perform(loginRequest(loginId, PASSWORD, ip).header("X-Forwarded-For", randomIp()))
                .andExpect(status().isTooManyRequests());

        // 신뢰 프록시 뒤에서는 실제 클라이언트별로 센다. 막힌 IP의 사용자만 막히고 같은 프록시의 다른 사용자는 로그인된다.
        mockMvc.perform(loginRequest(loginId, PASSWORD, PROXY).header("X-Forwarded-For", "1.1.1.1, " + ip))
                .andExpect(status().isTooManyRequests());
        mockMvc.perform(loginRequest(loginId, PASSWORD, PROXY).header("X-Forwarded-For", randomIp()))
                .andExpect(status().isOk());
    }

    @Test
    void logoutRejectsAccessTokensOfThatSessionOnly() throws Exception {
        Session phone = session(login(loginId, PASSWORD, ip));
        Session pc = session(login(loginId, PASSWORD, ip));
        Session phoneRefreshed = session(refresh(phone).andExpect(status().isOk()));
        // 회전한 뒤에도 같은 세션의 이전 액세스 토큰은 만료 전까지 쓸 수 있다.
        for (Session active : List.of(phone, phoneRefreshed, pc)) {
            me(active).andExpect(status().isOk());
        }

        logout(phoneRefreshed, phoneRefreshed.cookie()).andExpect(status().isNoContent());

        for (Session loggedOut : List.of(phone, phoneRefreshed)) {
            me(loggedOut).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
            mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, loggedOut.bearer()))
                    .andExpect(status().isUnauthorized());
        }
        refresh(phoneRefreshed).andExpect(status().isUnauthorized());
        me(pc).andExpect(status().isOk());
        refresh(pc).andExpect(status().isOk());
        me(pc).andExpect(status().isOk());
    }

    @Test
    void logoutWithoutRefreshCookieStillEndsTheSession() throws Exception {
        Session session = session(login(loginId, PASSWORD, ip));
        logout(session, null).andExpect(status().isNoContent());
        me(session).andExpect(status().isUnauthorized());
        refresh(session).andExpect(status().isUnauthorized());
    }

    @Test
    void passwordChangeEndsAllSessionsImmediately() throws Exception {
        Session current = session(login(loginId, PASSWORD, ip));
        Session other = session(login(loginId, PASSWORD, ip));
        mockMvc.perform(patch("/api/v1/users/me/password")
                        .header(HttpHeaders.AUTHORIZATION, current.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"new-password-1\"}"))
                .andExpect(status().isNoContent());
        me(current).andExpect(status().isUnauthorized());
        me(other).andExpect(status().isUnauthorized());
        login(loginId, "new-password-1", ip).andExpect(status().isOk());
    }

    @Test
    void expiredSessionOrForeignSessionIdIsRejected() throws Exception {
        Session session = session(login(loginId, PASSWORD, ip));
        jdbcTemplate.update("UPDATE refresh_sessions SET issued_at = '2020-01-01', expires_at = '2020-01-02' WHERE user_id = ?",
                userId);
        me(session).andExpect(status().isUnauthorized());
        Session moved = session(login(loginId, PASSWORD, ip));
        jdbcTemplate.update("UPDATE refresh_sessions SET user_id = ? WHERE user_id = ?", otherUserId, userId);
        me(moved).andExpect(status().isUnauthorized());
    }

    /** 세션 조회는 회전 이력 길이와 관계없이 family 인덱스로 한 행만 읽어야 한다. */
    @Test
    void sessionCheckUsesFamilyIndex() {
        UUID family = UUID.randomUUID();
        Instant now = Instant.now();
        for (int i = 0; i < 50; i++) {
            authRepository.createRefreshSession(userId, digests.refreshTokenHash(family + ":" + i), family, now,
                    now.plusSeconds(60));
        }
        Map<String, Object> plan = jdbcTemplate.queryForMap(
                """
                EXPLAIN FORMAT=TRADITIONAL SELECT id, user_id, family_id, expires_at, revoked_at FROM refresh_sessions
                WHERE family_id = UNHEX(?) ORDER BY id DESC LIMIT 1
                """,
                family.toString().replace("-", ""));
        assertEquals("idx_refresh_sessions_family", plan.get("key"), plan.toString());
        assertFalse(String.valueOf(plan.get("Extra")).contains("filesort"), plan.toString());
    }

    @Test
    void personalResponsesAreNotStoredAndKeepVersionContract() throws Exception {
        long tripId = insertTrip(userId, today().plusDays(1), today().plusDays(3));
        String trip = "/api/v1/trips/" + tripId;
        for (String path : List.of("/api/v1/users/me", "/api/v1/trips", trip, trip + "/budget", trip + "/places",
                trip + "/expenses", trip + "/reports/summary", trip + "/receipts", "/api/v1/notifications",
                "/api/v1/users/me/notification-preferences", trip + "/expenses/999999999")) {
            mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer))
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        }
        login(loginId, PASSWORD, ip).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(get("/api/v1/trips"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));

        String etag = mockMvc.perform(get(trip).header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(header().string(HttpHeaders.ETAG, quoted(tripVersion(tripId))))
                .andReturn().getResponse().getHeader(HttpHeaders.ETAG);
        mockMvc.perform(patch(trip).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, etag)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"renamed\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ETAG, quoted(tripVersion(tripId))));
        mockMvc.perform(patch(trip).header(HttpHeaders.AUTHORIZATION, bearer).header(HttpHeaders.IF_MATCH, etag)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"stale\"}"))
                .andExpect(status().isPreconditionFailed());
    }

    private record Session(String bearer, Cookie cookie) {
    }

    private static Session session(ResultActions result) throws Exception {
        MockHttpServletResponse response = result.andExpect(status().isOk()).andReturn().getResponse();
        return new Session("Bearer " + JsonPath.read(response.getContentAsString(), "$.accessToken"),
                response.getCookie("refreshToken"));
    }

    private ResultActions login(String id, String password, String clientIp) throws Exception {
        trackLogin(id);
        return mockMvc.perform(track(loginRequest(id, password, clientIp), clientIp));
    }

    private static MockHttpServletRequestBuilder loginRequest(String id, String password, String clientIp) {
        return post("/api/v1/auth/login")
                .with(request -> {
                    request.setRemoteAddr(clientIp);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + id + "\",\"password\":\"" + password + "\"}");
    }

    private ResultActions refresh(Session session) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, "https://app.example.com")
                .header("X-Refresh-Request", "1")
                .cookie(session.cookie()));
    }

    private ResultActions logout(Session session, Cookie cookie) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/auth/logout")
                .header(HttpHeaders.AUTHORIZATION, session.bearer())
                .header(HttpHeaders.ORIGIN, "https://app.example.com")
                .header("X-Refresh-Request", "1");
        return mockMvc.perform(cookie == null ? request : request.cookie(cookie));
    }

    private ResultActions me(Session session) throws Exception {
        return mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, session.bearer()));
    }

    private static String withoutTraceId(MockHttpServletResponse response) throws Exception {
        return response.getContentAsString().replaceAll("\"traceId\":\"[^\"]*\"", "");
    }

    private MockHttpServletRequestBuilder track(MockHttpServletRequestBuilder request, String clientIp) {
        bucketKeys.add(digests.rateLimitScopeHash("address", clientIp));
        return request;
    }

    private void trackLogin(String id) {
        String key = jdbcTemplate.queryForObject(
                "SELECT HEX(WEIGHT_STRING(CONVERT(? USING utf8mb4) COLLATE utf8mb4_unicode_ci))", String.class, id);
        bucketKeys.add(digests.rateLimitScopeHash("login", key));
    }

    private int attempts(String scope, String value) {
        return jdbcTemplate.queryForList("SELECT attempts FROM auth_login_rate_limits WHERE scope_hash = ?",
                Integer.class, digests.rateLimitScopeHash(scope, value)).stream().findFirst().orElse(0);
    }

    private String loginIdOf(long id) {
        return jdbcTemplate.queryForObject("SELECT login_id FROM users WHERE id = ?", String.class, id);
    }

    /** 벤치마크용 대역(198.18.0.0/15). 실행마다 겹치지 않게 무작위로 고른다. */
    private static String randomIp() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return "198." + random.nextInt(18, 20) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
    }
}
