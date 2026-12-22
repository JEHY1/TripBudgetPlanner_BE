package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.external.TransportApiException.Kind;
import com.ssafy.planner.external.TourApiMockServer.Response;
import com.ssafy.planner.model.TransportMode;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** 제공처 오류를 코드로만 나누고 키를 예외에 남기지 않는다. */
class HttpTransportApiClientTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 23);
    private TourApiMockServer server;

    @BeforeEach
    void start() throws Exception {
        server = new TourApiMockServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @ParameterizedTest
    @CsvSource({"23,RATE_LIMITED", "22,QUOTA", "20,AUTH", "30,AUTH", "31,AUTH", "01,TEMPORARY", "99,TEMPORARY"})
    void mapsGatewayCodes(String code, Kind kind) {
        server.handler(request -> Response.json(TourApiMockServer.gatewayError(code, "secret-key")));
        TransportApiException failure = fail("secret-key", server.baseUrl());
        assertEquals(kind, failure.kind());
        assertNoKey(failure, "secret-key");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "{}", "<html>secret-key</html>",
            "{\"response\":{\"header\":{\"resultCode\":\"00\"}}}",
            "{\"response\":{\"header\":{\"resultCode\":\"00\"},\"body\":{\"items\":\"\",\"totalCount\":3}}}"})
    void treatsBrokenBodiesAsFailuresInsteadOfNoResult(String body) {
        server.handler(request -> Response.json(body));
        TransportApiException failure = fail("secret-key", server.baseUrl());
        assertEquals(Kind.TEMPORARY, failure.kind());
        assertNoKey(failure, "secret-key");
    }

    /** 읽지 못한 편을 빼고 주면 남은 편이 가장 싼 것처럼 보이므로 조회 실패로 본다. */
    @ParameterizedTest
    @ValueSource(strings = {"[59800]", "[]", "{\"a\":1}"})
    void treatsUnreadableFieldsAsFailures(String charge) {
        server.handler(request -> Response.json("{\"response\":{\"header\":{\"resultCode\":\"00\"},\"body\":{\"items\":"
                + "{\"item\":[{\"depplandtime\":\"" + DATE.toString().replace("-", "") + "090000\",\"adultcharge\":" + charge
                + "}]},\"totalCount\":1}}}"));
        TransportApiException failure = fail("secret-key", server.baseUrl());
        assertEquals(Kind.TEMPORARY, failure.kind());
        assertEquals("UNEXPECTED_FIELD", failure.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"response\":{\"header\":{\"resultCode\":\"00\"},\"body\":{\"items\":\"\",\"totalCount\":0}}}",
            "{\"response\":{\"header\":{\"resultCode\":\"03\"}}}"})
    void readsAnEmptyResult(String body) {
        server.handler(request -> Response.json(body));
        TransportApiClient.Page<?> page = client("k", server.baseUrl()).trips(TransportMode.TRAIN, "a", "b", DATE, 1);
        assertTrue(page.items().isEmpty());
        assertTrue(page.last());
    }

    @Test
    void keepsTheKeyOutOfConnectionAndAddressErrors() {
        assertNoKey(fail("secret-key", "http://127.0.0.1:1"), "secret-key");
        assertNoKey(fail("secret-key%zz bad", server.baseUrl()), "secret-key");
        assertNoKey(fail("secret-key", "http://bad host"), "secret-key");
        assertFalse(properties("secret-key", server.baseUrl()).toString().contains("secret-key"));
    }

    @Test
    void doesNotFollowRedirectsWithTheKey() {
        server.handler(request -> new Response(302, ""));
        assertEquals(Kind.TEMPORARY, fail("secret-key", server.baseUrl()).kind());
        assertEquals(1, server.requests().size());
    }

    private TransportApiException fail(String key, String baseUrl) {
        return assertThrows(TransportApiException.class,
                () -> client(key, baseUrl).trips(TransportMode.TRAIN, "a", "b", DATE, 1));
    }

    private static TransportApiClient client(String key, String baseUrl) {
        return new HttpTransportApiClient(
                HttpClient.newHttpClient(), properties(key, baseUrl), JsonMapper.builder().build());
    }

    private static TransportProperties properties(String key, String baseUrl) {
        return new TransportProperties(true, key, baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(2),
                Duration.ofSeconds(5), Duration.ofMillis(1), 2, 44, 100, 100, 60, 100, 6);
    }

    private static void assertNoKey(Throwable failure, String key) {
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        assertFalse(trace.toString().contains(key));
        assertTrue(failure.getMessage() == null || !failure.getMessage().contains("serviceKey"));
    }
}
