package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.config.ReceiptOcrProperties;
import com.ssafy.planner.external.OcrMockServer.Response;
import com.ssafy.planner.external.ReceiptOcrClient.OcrItem;
import com.ssafy.planner.external.ReceiptOcrClient.OcrResult;
import com.ssafy.planner.external.ReceiptOcrClient.ReceiptOcrException;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Azure prebuilt-receipt 응답 샘플(공식 문서 예시 구조)로 매핑·폴링·오류 분류를 확인한다. 실제 API는 호출하지 않는다. */
class AzureReceiptOcrClientTest {
    private static final String KEY = "test-azure-key";
    private static final String RUNNING = "{\"status\":\"running\",\"createdDateTime\":\"2026-12-18T01:00:00Z\"}";

    private OcrMockServer server;
    private ReceiptOcrProperties properties;
    private AzureReceiptOcrClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new OcrMockServer();
        properties = new ReceiptOcrProperties();
        properties.setTimeout(Duration.ofSeconds(5));
        properties.getAzure().setEndpoint(server.baseUrl() + "/");
        properties.getAzure().setKey(KEY);
        properties.getAzure().setPollInterval(Duration.ofMillis(10));
        client = new AzureReceiptOcrClient(HttpClient.newHttpClient(), properties, JsonMapper.builder().build());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void submitsImagePollsOperationAndMapsFields() {
        AtomicInteger polls = new AtomicInteger();
        server.handler(request -> {
            if ("POST".equals(request.method())) {
                return new Response(202, "", Map.of(
                        "Operation-Location", server.baseUrl()
                                + "/documentintelligence/documentModels/prebuilt-receipt/analyzeResults/op-1?api-version=2024-11-30"));
            }
            return polls.incrementAndGet() < 2
                    ? Response.json(200, RUNNING)
                    : Response.json(200, OcrMockServer.fixture("azure-receipt-succeeded.json"));
        });

        OcrResult result = client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg");

        assertEquals("예시커피 강남점", result.merchantName());
        assertEquals(LocalDate.of(2026, 12, 17), result.transactionDate());
        assertEquals(15_500L, result.totalAmount());
        assertEquals("KRW", result.currency());
        assertEquals(List.of(
                new OcrItem("아메리카노", new BigDecimal("2"), 9_000L),
                new OcrItem("치즈케이크", new BigDecimal("1"), 6_500L)), result.items());
        assertEquals(Map.of(
                "merchantName", 0.951,
                "transactionDate", 0.989,
                "totalAmount", 0.972,
                "currency", 0.972,
                "items", 0.87), result.confidence());

        OcrMockServer.Request submit = server.requests().getFirst();
        assertEquals("/documentintelligence/documentModels/prebuilt-receipt:analyze", submit.path());
        assertEquals("api-version=2024-11-30&locale=ko-KR", submit.rawQuery());
        assertEquals(KEY, submit.header("Ocp-Apim-Subscription-Key"));
        assertEquals("image/jpeg", submit.header("Content-Type"));
        assertArrayEquals(OcrMockServer.fakeJpeg(), submit.body());
        OcrMockServer.Request poll = server.requests().get(1);
        assertEquals("GET", poll.method());
        assertEquals(KEY, poll.header("Ocp-Apim-Subscription-Key"));
        assertEquals(3, server.requests().size());
    }

    @Test
    void foreignCurrencyAmountIsRoundedAndContentFallbackUsed() {
        OcrResult result = AzureReceiptOcrClient.map(JsonMapper.builder().build()
                .readTree(OcrMockServer.fixture("azure-receipt-usd.json")));

        assertEquals("Contoso", result.merchantName());
        assertEquals(15L, result.totalAmount(), "계약 금액은 정수라 14.5는 반올림한다");
        assertEquals("USD", result.currency());
        assertEquals(null, result.transactionDate());
        assertEquals(Map.of("merchantName", 0.62, "totalAmount", 0.958, "currency", 0.958), result.confidence());
    }

    @Test
    void noDocumentMeansEmptyResult() {
        OcrResult result = AzureReceiptOcrClient.map(JsonMapper.builder().build()
                .readTree("{\"status\":\"succeeded\",\"analyzeResult\":{\"documents\":[]}}"));
        assertEquals(OcrResult.empty(), result);
    }

    @Test
    void failedOperationIsUnreadableOnlyWhenImageIsTheCause() {
        assertFailedOperationCode("{\"code\":\"InternalServerError\"}", "OCR_PROVIDER_ERROR");
        assertFailedOperationCode("{\"code\":\"InvalidContent\"}", "OCR_UNREADABLE");
        // 공식 문서 예시처럼 맨 위 코드는 일반 코드이고 원인이 details에 있는 경우
        assertFailedOperationCode("{\"code\":\"InternalServerError\",\"details\":[{\"code\":\"InvalidContentDimensions\"}]}",
                "OCR_UNREADABLE");
    }

    private void assertFailedOperationCode(String error, String expected) {
        server.handler(request -> "POST".equals(request.method())
                ? new Response(202, "", Map.of("Operation-Location", server.baseUrl() + "/op"))
                : Response.json(200, "{\"status\":\"failed\",\"error\":" + error + "}"));
        assertEquals(expected, codeOf(() -> client.recognize(OcrMockServer.fakeJpeg(), "image/png")));
    }

    @Test
    void classifiesSubmitErrors() {
        assertSubmitCode(401, "OCR_PROVIDER_AUTH_FAILED");
        assertSubmitCode(429, "OCR_RATE_LIMITED");
        assertSubmitCode(415, "OCR_UNSUPPORTED_IMAGE");
        assertSubmitCode(400, "OCR_PROVIDER_ERROR");
        assertSubmitCode(500, "OCR_PROVIDER_ERROR");
    }

    @Test
    void stopsPollingAtTimeout() {
        properties.setTimeout(Duration.ofMillis(300));
        client = new AzureReceiptOcrClient(HttpClient.newHttpClient(), properties, JsonMapper.builder().build());
        server.handler(request -> "POST".equals(request.method())
                ? new Response(202, "", Map.of("Operation-Location", server.baseUrl() + "/op"))
                : Response.json(200, RUNNING));

        assertEquals("OCR_TIMEOUT", codeOf(() -> client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg")));
    }

    @Test
    void rejectsWebpBeforeCallingProvider() {
        assertEquals("OCR_UNSUPPORTED_IMAGE", codeOf(() -> client.recognize(new byte[] {1}, "image/webp")));
        assertTrue(server.requests().isEmpty());
    }

    private void assertSubmitCode(int status, String expected) {
        server.handler(request -> Response.json(status, "{\"error\":{\"code\":\"X\",\"message\":\"detail\"}}"));
        assertEquals(expected, codeOf(() -> client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg")));
    }

    private static String codeOf(Runnable call) {
        return assertThrows(ReceiptOcrException.class, call::run).code();
    }
}
