package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.PerformanceApiException.Kind;
import com.ssafy.planner.external.TourApiMockServer.Response;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HttpPerformanceApiClientTest {
    private static final String KEY = "secret/key+0123==";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);

    private TourApiMockServer server;

    @BeforeEach
    void start() throws IOException {
        server = new TourApiMockServer();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void readsAListPage() {
        server.handler(request -> new Response(200, ok("""
                <totalCount>675</totalCount><PageNo>2</PageNo><items><item><serviceName>공연</serviceName><seq>414282</seq>
                <title>&amp;lt;이성산성&amp;gt;</title><startDate>20261227</startDate><endDate>20261228</endDate>
                <place>대덕문화전당</place><realmName>음악/콘서트</realmName><area>대구</area><sigungu/></item></items>""")));

        PerformanceApiClient.ListPage page = client(KEY).list(DAY, DAY.plusDays(92), 2);

        assertEquals(675, page.totalCount());
        PerformanceApiClient.Item item = page.items().getFirst();
        assertEquals("414282", item.externalId());
        assertEquals("&lt;이성산성&gt;", item.title());
        assertEquals("20261227", item.startDate());
        assertEquals("음악/콘서트", item.realm());
        assertNull(item.sigungu());
        TourApiMockServer.Request request = server.requests().getFirst();
        assertEquals("period2", request.operation());
        assertEquals(KEY, request.params().get("serviceKey"));
        assertEquals("2", request.params().get("PageNo"));
        assertEquals("500", request.params().get("numOfrows"));
        assertEquals("20261222", request.params().get("from"));
        assertEquals("20270324", request.params().get("to"));
        assertEquals("A", request.params().get("serviceTp"));
    }

    @Test
    void sendsAnAlreadyEncodedKeyAsIs() {
        server.handler(request -> new Response(200, ok("<totalCount>0</totalCount><items/>")));

        client("secret%2Fkey%3D%3D").list(DAY, DAY, 1);

        assertTrue(server.requests().getFirst().rawQuery().contains("serviceKey=secret%2Fkey%3D%3D&"));
    }

    @Test
    void readsADetailAndAnEmptyOne() {
        server.handler(request -> new Response(200, ok(request.params().get("seq").equals("1")
                ? "<items><item><seq>1</seq><price>전석 10,000원</price><url>https://a.kr/1</url></item></items>"
                : "<items/>")));

        assertEquals(new PerformanceApiClient.Detail("전석 10,000원", "https://a.kr/1"),
                client(KEY).detail("1").orElseThrow());
        assertTrue(client(KEY).detail("2").isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"200,23,RATE_LIMITED", "200,22,QUOTA", "403,30,AUTH", "200,99,TEMPORARY"})
    void classifiesProviderErrors(int status, String code, Kind kind) {
        server.handler(request -> new Response(status, TourApiMockServer.gatewayError(code, "ERROR")));

        assertFailure(kind, code);
    }

    @ParameterizedTest
    @CsvSource({"500,TEMPORARY,HTTP_500", "429,RATE_LIMITED,HTTP_429", "403,AUTH,HTTP_403", "200,TEMPORARY,INVALID_XML"})
    void classifiesAnswersThatAreNotXml(int status, Kind kind, String code) {
        server.handler(request -> new Response(status, "Unexpected"));

        assertFailure(kind, code);
    }

    @Test
    void refusesADtd() {
        server.handler(request -> new Response(200,
                "<!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" + ok("<items>&x;</items>")));

        assertFailure(Kind.TEMPORARY, "INVALID_XML");
    }

    @Test
    void doesNotReadAnIncompleteAnswerAsEmpty() {
        server.handler(request -> new Response(200, ok("")));

        assertFailure(Kind.TEMPORARY, "MISSING_ITEMS");
        assertEquals("MISSING_TOTAL_COUNT", assertThrows(PerformanceApiException.class,
                () -> client(KEY).list(DAY, DAY, 1)).code());
    }

    @Test
    void stopsWaitingAfterTheCallTimeout() {
        server.handler(request -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            return new Response(200, ok("<items/>"));
        });

        assertFailure(Kind.TEMPORARY, "TIMEOUT");
    }

    @Test
    void doesNotCallWithoutAKey() {
        assertThrows(PerformanceApiException.class, () -> client("").detail("1"));
        assertTrue(server.requests().isEmpty());
    }

    private void assertFailure(Kind kind, String code) {
        PerformanceApiException exception =
                assertThrows(PerformanceApiException.class, () -> client(KEY).detail("1"));
        assertEquals(kind, exception.kind());
        assertEquals(code, exception.code());
        assertNull(exception.getCause());
        assertFalse(exception.toString().contains("secret"));
    }

    private PerformanceApiClient client(String key) {
        PerformanceProperties properties = new PerformanceProperties(true, key, server.baseUrl(),
                Duration.ofSeconds(1), Duration.ofMillis(700), Duration.ZERO, Duration.ZERO, 93, 500, 10, 10, 10);
        return new HttpPerformanceApiClient(HttpClient.newHttpClient(), properties);
    }

    private static String ok(String body) {
        return "<response><header><resultCode>00</resultCode><resultMsg>정상</resultMsg></header><body>" + body
                + "</body></response>";
    }
}
