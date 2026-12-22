package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;

/** 첫 로그인 튜토리얼 완료 기억(결정 D49)을 가입부터 탈퇴까지 실제 HTTP 흐름으로 확인한다. */
@TestPropertySource(properties = "ssafy.auth.allowed-origins=https://app.example.com")
class TutorialCompletionIntegrationTest extends ApiIntegrationTestSupport {
    private static final String PATH = "/api/v1/users/me/tutorial-completion";
    private static final String PASSWORD = "correct-password";

    private String loginId;

    @BeforeEach
    void newLoginId() {
        loginId = "it-tutorial-" + UUID.randomUUID();
    }

    @AfterEach
    void deleteRegistered() {
        jdbcTemplate.update("UPDATE refresh_sessions s JOIN users u ON u.id = s.user_id SET s.replaced_by_id = NULL"
                + " WHERE u.login_id = ?", loginId);
        jdbcTemplate.update("DELETE s FROM refresh_sessions s JOIN users u ON u.id = s.user_id WHERE u.login_id = ?",
                loginId);
        jdbcTemplate.update("DELETE FROM users WHERE login_id = ?", loginId);
    }

    @Test
    void newUserIsFalseAndEveryUserResponseIsTrueAfterCompletion() throws Exception {
        register().andExpect(status().isCreated()).andExpect(jsonPath("$.tutorialCompleted").value(false));
        String phone = bearer(login(false));
        me(phone, false);
        updateNickname(phone, false);

        complete(phone);

        me(phone, true);
        updateNickname(phone, true);
        // 다른 기기의 로그인과 토큰 갱신 뒤에도 끝낸 것으로 보인다.
        MockHttpServletResponse computer = login(true);
        Cookie refresh = computer.getCookie("refreshToken");
        assertNotNull(refresh);
        MockHttpServletResponse refreshed = mockMvc.perform(post("/api/v1/auth/refresh").cookie(refresh)
                        .header(HttpHeaders.ORIGIN, "https://app.example.com").header("X-Refresh-Request", "1"))
                .andExpect(status().isOk()).andReturn().getResponse();
        me(bearer(refreshed), true);
    }

    @Test
    void repeatingKeepsFirstTimeAndTouchesOnlyThisUser() throws Exception {
        Map<String, Object> other = row(otherUserId);
        Object updatedAt = row(userId).get("updated_at");

        complete(bearerFor(userId));
        jdbcTemplate.update("UPDATE users SET tutorial_completed_at = '2026-01-02 03:04:05.678' WHERE id = ?", userId);
        Map<String, Object> first = row(userId);
        complete(bearerFor(userId));
        complete(bearerFor(userId));

        assertEquals(first, row(userId));
        assertEquals(updatedAt, first.get("updated_at"));
        assertEquals(other, row(otherUserId));
        me(bearerFor(otherUserId), false);
    }

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(put(PATH)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mockMvc.perform(put(PATH).header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void withdrawalStillWorksAndReregistrationStartsOver() throws Exception {
        register().andExpect(status().isCreated());
        String token = bearer(login(false));
        complete(token);

        mockMvc.perform(post("/api/v1/users/me/withdrawal").header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isNoContent());

        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE login_id = ?", Integer.class, loginId));
        mockMvc.perform(put(PATH).header(HttpHeaders.AUTHORIZATION, token)).andExpect(status().isUnauthorized());
        register().andExpect(status().isCreated()).andExpect(jsonPath("$.tutorialCompleted").value(false));
    }

    private ResultActions register() throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\",\"nickname\":\"it\"}"));
    }

    private MockHttpServletResponse login(boolean expected) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginId\":\"" + loginId + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.tutorialCompleted").value(expected))
                .andReturn().getResponse();
    }

    private void complete(String token) throws Exception {
        mockMvc.perform(put(PATH).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    private void me(String token, boolean expected) throws Exception {
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tutorialCompleted").value(expected));
    }

    private void updateNickname(String token, boolean expected) throws Exception {
        mockMvc.perform(patch("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\"새이름\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tutorialCompleted").value(expected));
    }

    private static String bearer(MockHttpServletResponse response) throws Exception {
        return "Bearer " + JsonPath.<String>read(response.getContentAsString(), "$.accessToken");
    }

    private Map<String, Object> row(long id) {
        return jdbcTemplate.queryForMap("SELECT * FROM users WHERE id = ?", id);
    }
}
