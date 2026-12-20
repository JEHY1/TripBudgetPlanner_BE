package com.ssafy.planner.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/** AI 키와 기상청 키가 없는 기본 설정(결정 D42): 서버는 기동하고 챗봇만 꺼진다. */
class ChatUnavailableIntegrationTest extends ApiIntegrationTestSupport {
    @Test
    void onlyTheAssistantIsOffWithoutKeys() throws Exception {
        mockMvc.perform(get("/api/v1/chat/status").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.unavailableReason").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.weatherAvailable").value(false))
                .andExpect(jsonPath("$.maxMessageLength").value(500))
                .andExpect(jsonPath("$.usage.remaining").value(30))
                .andExpect(jsonPath("$.quickQuestions[0].id").value("RAINY_DAY"));
        mockMvc.perform(post("/api/v1/chat/messages")
                        .header(HttpHeaders.AUTHORIZATION, bearer)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":null,\"tripId\":null,\"message\":\"질문\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CHAT_UNAVAILABLE"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chat_turns WHERE user_id = ?", Integer.class, userId));
        // 지난 대화 조회와 다른 기능은 그대로 쓸 수 있다.
        mockMvc.perform(get("/api/v1/chat/conversations").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/trips").header(HttpHeaders.AUTHORIZATION, bearer)).andExpect(status().isOk());
    }
}
