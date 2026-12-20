package com.ssafy.planner.external;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** AI(OpenAI 호환 Chat Completions)와 기상청을 대신하는 로컬 목 서버. */
public final class ChatMockServer implements AutoCloseable {
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    public record Response(int status, String body) {
    }

    public record KmaRequest(String operation, Map<String, String> params) {
    }

    private static final Response REASONING_REJECTED = new Response(400, """
            {"error": {"message": "Function tools require reasoning_effort none.",
             "type": "invalid_request_error", "param": "reasoning_effort", "code": null}}
            """);

    private final HttpServer server;
    private final List<JsonNode> aiRequests = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private final List<KmaRequest> kmaRequests = new CopyOnWriteArrayList<>();
    private volatile Function<JsonNode, Response> ai = request -> new Response(500, "{}");
    private volatile Function<KmaRequest, Response> kma = request -> new Response(500, "");

    public ChatMockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "chat-mock");
            thread.setDaemon(true);
            return thread;
        }));
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            aiRequests.add(request);
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            send(exchange, rejectsReasoning(request) ? REASONING_REJECTED : ai.apply(request));
        });
        server.createContext("/kma/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Map<String, String> params = new LinkedHashMap<>();
            for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                params.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
            KmaRequest request = new KmaRequest(path.substring(path.lastIndexOf('/') + 1), params);
            kmaRequests.add(request);
            send(exchange, kma.apply(request));
        });
        server.start();
    }

    /** gpt-6-luna처럼 도구가 있는 요청은 reasoning_effort가 none일 때만 받는다(보내지 않아도 거절). */
    private static boolean rejectsReasoning(JsonNode request) {
        return !request.path("tools").isEmpty() && !"none".equals(request.path("reasoning_effort").asString(""));
    }

    private static void send(com.sun.net.httpserver.HttpExchange exchange, Response response) throws IOException {
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    public String aiBaseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    public String kmaBaseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/kma";
    }

    public void ai(Function<JsonNode, Response> handler) {
        ai = handler;
    }

    /** 호출한 순서대로 응답한다. 다 쓰면 500. */
    public void aiReplies(Response... responses) {
        List<Response> queue = new ArrayList<>(List.of(responses));
        ai = request -> {
            synchronized (queue) {
                return queue.isEmpty() ? new Response(500, "{}") : queue.remove(0);
            }
        };
    }

    public void kma(Function<KmaRequest, Response> handler) {
        kma = handler;
    }

    public List<JsonNode> aiRequests() {
        return aiRequests;
    }

    public List<String> authorizations() {
        return authorizations;
    }

    public List<KmaRequest> kmaRequests() {
        return kmaRequests;
    }

    public void reset() {
        aiRequests.clear();
        authorizations.clear();
        kmaRequests.clear();
        ai = request -> new Response(500, "{}");
        kma = request -> new Response(500, "");
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** 최종 답. placeIds마다 이유 "이유"를 붙인다. */
    public static Response answer(String text, Object... placeIds) {
        List<Map<String, String>> places = new ArrayList<>();
        for (Object id : placeIds) {
            places.add(Map.of("id", String.valueOf(id), "reason", "이유"));
        }
        return content(MAPPER.writeValueAsString(Map.of("answer", text, "places", places)));
    }

    public static Response content(String content) {
        return completion(Map.of("role", "assistant", "content", content), "stop");
    }

    /** 이름과 인자(JSON)를 번갈아 받는다. */
    public static Response toolCalls(String... namesAndArguments) {
        List<Map<String, Object>> calls = new ArrayList<>();
        for (int i = 0; i < namesAndArguments.length; i += 2) {
            calls.add(Map.of("id", "call_" + i, "type", "function",
                    "function", Map.of("name", namesAndArguments[i], "arguments", namesAndArguments[i + 1])));
        }
        return completion(Map.of("role", "assistant", "content", "", "tool_calls", calls), "tool_calls");
    }

    private static Response completion(Map<String, Object> message, String finishReason) {
        return new Response(200, MAPPER.writeValueAsString(Map.of(
                "id", "chatcmpl-it", "object", "chat.completion", "created", 1_700_000_000L, "model", "it-model",
                "choices", List.of(Map.of("index", 0, "message", message, "finish_reason", finishReason)),
                "usage", Map.of("prompt_tokens", 100, "completion_tokens", 20, "total_tokens", 120))));
    }

    /** 요청에서 마지막 도구 결과를 읽는다. */
    public static JsonNode lastToolResult(JsonNode request) {
        JsonNode messages = request.path("messages");
        return MAPPER.readTree(messages.get(messages.size() - 1).path("content").asString());
    }

    public static Response kmaItems(List<? extends Map<String, ?>> items) {
        return new Response(200, MAPPER.writeValueAsString(Map.of("response", Map.of(
                "header", Map.of("resultCode", "00", "resultMsg", "NORMAL_SERVICE"),
                "body", Map.of("dataType", "JSON", "items", Map.of("item", items),
                        "pageNo", 1, "numOfRows", 1000, "totalCount", items.size())))));
    }

    public static Response kmaNoData() {
        return new Response(200,
                "{\"response\":{\"header\":{\"resultCode\":\"03\",\"resultMsg\":\"NO_DATA\"}}}");
    }
}
