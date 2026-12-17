package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** CLOVA 영수증 V2 응답 샘플(공식 문서 예시 구조)로 매핑과 오류 분류를 확인한다. 실제 API는 호출하지 않는다. */
class ClovaReceiptOcrClientTest {
    private static final String SECRET = "test-clova-secret";

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private OcrMockServer server;
    private ClovaReceiptOcrClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new OcrMockServer();
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        properties.setTimeout(Duration.ofSeconds(5));
        properties.getClova().setInvokeUrl(server.baseUrl() + "/custom/v1/1234/abcd/document/receipt");
        properties.getClova().setSecret(SECRET);
        properties.getClova().setMinInterval(Duration.ZERO);
        client = new ClovaReceiptOcrClient(HttpClient.newHttpClient(), properties, objectMapper);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void mapsFullReceiptToContractFields() {
        server.handler(request -> Response.json(200, OcrMockServer.fixture("clova-receipt-success.json")));

        OcrResult result = client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg");

        assertEquals("예시커피 강남점", result.merchantName());
        assertEquals(LocalDate.of(2026, 12, 17), result.transactionDate());
        assertEquals(15_500L, result.totalAmount());
        assertEquals("KRW", result.currency());
        assertEquals(List.of(
                new OcrItem("아메리카노", new BigDecimal("2"), 9_000L),
                new OcrItem("치즈케이크", new BigDecimal("1"), 6_500L)), result.items());
        assertEquals(Map.of(
                "merchantName", 0.93,
                "transactionDate", 0.97,
                "totalAmount", 0.96,
                "items", 0.84), result.confidence());
    }

    @Test
    void sendsV2JsonRequestWithSecretHeaderAndBase64Image() throws Exception {
        server.handler(request -> Response.json(200, OcrMockServer.fixture("clova-receipt-success.json")));

        client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg");

        OcrMockServer.Request request = server.requests().getFirst();
        assertEquals("POST", request.method());
        assertEquals("/custom/v1/1234/abcd/document/receipt", request.path());
        assertEquals(SECRET, request.header("X-OCR-SECRET"));
        assertTrue(request.header("Content-Type").startsWith("application/json"));
        JsonNode body = objectMapper.readTree(request.bodyText());
        assertEquals("V2", body.path("version").asString());
        assertFalse(body.path("requestId").asString().isBlank());
        assertTrue(body.path("timestamp").isNumber());
        JsonNode image = body.path("images").path(0);
        assertEquals("jpg", image.path("format").asString());
        assertEquals(Base64.getEncoder().encodeToString(OcrMockServer.fakeJpeg()), image.path("data").asString());
    }

    @Test
    void partialResponseKeepsOnlyValidFieldsAndOmitsMissingConfidence() {
        server.handler(request -> Response.json(200, OcrMockServer.fixture("clova-receipt-partial.json")));

        OcrResult result = client.recognize(OcrMockServer.fakeJpeg(), "image/png");

        // formatted가 없으면 text를 쓴다. 신뢰도가 없는 필드는 맵에 넣지 않는다(검토 대상).
        assertEquals("(주)예시마트", result.merchantName());
        assertNull(result.transactionDate(), "13월 40일은 날짜로 만들지 않는다");
        assertEquals(12_300L, result.totalAmount());
        assertTrue(result.items().isEmpty());
        assertEquals(Map.of("totalAmount", 0.71), result.confidence());
    }

    @Test
    void imageLevelFailureIsUnreadable() {
        server.handler(request -> Response.json(200, OcrMockServer.fixture("clova-receipt-failure.json")));

        ReceiptOcrException exception = assertThrows(ReceiptOcrException.class,
                () -> client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg"));
        assertEquals("OCR_UNREADABLE", exception.code());
    }

    @Test
    void classifiesHttpErrorsWithoutLeakingBody() {
        assertCode(401, "{\"code\":\"0002\",\"message\":\"Secret key validate failed.\"}", "OCR_PROVIDER_AUTH_FAILED");
        assertCode(400, "{\"code\":\"0025\",\"message\":\"Calls to this api have exceeded the rate limit.\"}", "OCR_RATE_LIMITED");
        assertCode(400, "{\"code\":\"0023\",\"message\":\"API request count reach the upper limit.\"}", "OCR_RATE_LIMITED");
        assertCode(400, "{\"code\":\"0011\",\"message\":\"Request body invalid.\"}", "OCR_PROVIDER_ERROR");
        assertCode(500, "{\"code\":\"0501\",\"message\":\"OCR service error.\"}", "OCR_PROVIDER_ERROR");
        assertCode(502, "<html>bad gateway</html>", "OCR_PROVIDER_ERROR");
    }

    @Test
    void rejectsWebpBeforeCallingProvider() {
        ReceiptOcrException exception = assertThrows(ReceiptOcrException.class,
                () -> client.recognize(new byte[] {1}, "image/webp"));
        assertEquals("OCR_UNSUPPORTED_IMAGE", exception.code());
        assertTrue(server.requests().isEmpty());
    }

    @Test
    void requiresInvokeUrlAndSecret() {
        ReceiptOcrProperties empty = new ReceiptOcrProperties();
        assertThrows(IllegalStateException.class,
                () -> new ClovaReceiptOcrClient(HttpClient.newHttpClient(), empty, objectMapper));
    }

    private void assertCode(int status, String body, String expectedCode) {
        server.handler(request -> Response.json(status, body));
        ReceiptOcrException exception = assertThrows(ReceiptOcrException.class,
                () -> client.recognize(OcrMockServer.fakeJpeg(), "image/jpeg"));
        assertEquals(expectedCode, exception.code());
        assertFalse(exception.getMessage().contains(SECRET));
        assertFalse(exception.getMessage().contains("message"));
    }
}
