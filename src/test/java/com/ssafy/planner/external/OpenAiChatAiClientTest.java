package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.ChatProperties;
import com.ssafy.planner.external.ChatMockServer.Response;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

@ExtendWith(OutputCaptureExtension.class)
class OpenAiChatAiClientTest {
    private static final String API_KEY = "unit-test-key";
    private static final ToolDefinition TOOL = ToolDefinition.builder()
            .name("search_places").description("찾기").inputSchema("{\"type\":\"object\",\"properties\":{}}").build();

    private ChatMockServer server;

    @BeforeEach
    void start() throws IOException {
        server = new ChatMockServer();
        server.ai(request -> ChatMockServer.answer("답"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "none", " none "})
    void sendsNoneByDefault(String configured) {
        complete(configured, List.of(TOOL));

        assertEquals("none", request().path("reasoning_effort").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"omit", " OMIT "})
    void omitLeavesTheParameterOut(String configured) {
        complete(configured, List.of());

        assertFalse(request().has("reasoning_effort"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"low", "omit"})
    void toolsWithAnyOtherEffortAreRefused(String configured, CapturedOutput output) {
        ChatAiException exception = assertThrows(
                ChatAiException.class, () -> complete(configured, List.of(TOOL)));

        assertEquals(ChatAiException.Kind.REFUSED, exception.kind());
        assertEquals("HTTP_400", exception.code());
        assertTrue(output.getAll().contains(
                "AI refused: status=400 code=- type=invalid_request_error param=reasoning_effort"));
    }

    @Test
    void logsOnlyErrorIdentifiers(CapturedOutput output) {
        refuse(429, """
                {"error": {"message": "본문비밀 unit-test-key https://secret.example", "code": "insufficient_quota",
                 "type": "insufficient_quota", "param": "messages[3].content"}}
                """);

        String log = output.getAll();
        assertTrue(log.contains(
                "AI refused: status=429 code=insufficient_quota type=insufficient_quota param=messages[3].content"));
        for (String secret : List.of("비밀", API_KEY, "secret.example", "127.0.0.1")) {
            assertFalse(log.contains(secret), "로그에 남으면 안 되는 값: " + secret);
        }
    }

    @Test
    void hidesValuesThatAreNotIdentifiers(CapturedOutput output) {
        refuse(400, """
                {"error": {"message": "m", "code": "unit-test-key", "type": "https://secret.example/v1",
                 "param": "질문비밀\\nAI refused: forged"}}
                """);
        refuse(401, "{\"error\": {\"message\": \"m\", \"code\": \"" + "a".repeat(65) + "\", \"type\": 7}}");

        String log = output.getAll();
        assertTrue(log.contains("AI refused: status=400 code=invalid type=invalid param=invalid"));
        assertTrue(log.contains("AI refused: status=401 code=invalid type=invalid param=-"), log);
        for (String secret : List.of("비밀", API_KEY, "secret.example", "forged", "aaaa")) {
            assertFalse(log.contains(secret), "로그에 남으면 안 되는 값: " + secret);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "500 | {}", "502 | <html>본문비밀</html>", "400 | {\"error\": \"본문비밀\"}", "403 | []"})
    void unexpectedErrorBodiesStayRefusals(int status, String body, CapturedOutput output) {
        refuse(status, body);

        assertTrue(output.getAll().contains("AI refused: status=" + status + " code="));
        assertFalse(output.getAll().contains("비밀"));
    }

    private void refuse(int status, String body) {
        server.ai(request -> new Response(status, body));
        ChatAiException exception = assertThrows(ChatAiException.class, () -> complete("none", List.of(TOOL)));
        assertEquals(ChatAiException.Kind.REFUSED, exception.kind());
        assertEquals("HTTP_" + status, exception.code());
    }

    private void complete(String reasoningEffort, List<ToolDefinition> tools) {
        new OpenAiChatAiClient(new ChatProperties.Ai(
                API_KEY, server.aiBaseUrl(), "it-model", Duration.ofSeconds(5), 100, reasoningEffort))
                .complete(List.of(new UserMessage("질문비밀")), tools, true, Duration.ofSeconds(5));
    }

    private JsonNode request() {
        return server.aiRequests().getLast();
    }
}
