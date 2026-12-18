package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ssafy.planner.config.ReceiptOcrProperties;
import com.ssafy.planner.external.AzureReceiptOcrClient;
import com.ssafy.planner.external.OcrMockServer;
import com.ssafy.planner.external.OcrMockServer.Response;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptRepository;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** 공급자 오류별 운영 로그(결정 D26): 원인 코드와 수준이 남고 비밀값·주소·본문은 남지 않는다. Azure는 목 서버로 대신한다. */
class ReceiptOcrFailureLogTest {
    private static final String KEY = "secret-azure-key-value";
    private static final String BODY_MARKER = "provider-body-marker";

    private final ReceiptRepository repository = mock(ReceiptRepository.class);
    private final ReceiptImageStorage storage = mock(ReceiptImageStorage.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    private OcrMockServer server;
    private ReceiptOcrProcessor processor;

    @BeforeEach
    void setUp() throws Exception {
        server = new OcrMockServer();
        ReceiptOcrProperties properties = new ReceiptOcrProperties();
        properties.setTimeout(Duration.ofMillis(800));
        properties.getAzure().setEndpoint(server.baseUrl());
        properties.getAzure().setKey(KEY);
        properties.getAzure().setPollInterval(Duration.ofMillis(5));
        JsonMapper mapper = JsonMapper.builder().build();
        processor = new ReceiptOcrProcessor(repository, storage,
                new AzureReceiptOcrClient(HttpClient.newHttpClient(), properties, mapper),
                new ReceiptOcrImageConverter(), mapper, Clock.systemUTC());
        when(repository.findById(1L)).thenReturn(Optional.of(new ReceiptRecord(1L, 10L, 20L, "storage-key-marker",
                "image/jpeg", 8, new byte[32], "PROCESSING", null, null, null, null, null, null, null,
                Instant.now(), null, null, null, null)));
        when(storage.read(anyString())).thenReturn(Optional.of(OcrMockServer.fakeJpeg()));
        appender.start();
        root.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        root.detachAppender(appender);
        server.close();
    }

    @ParameterizedTest
    @CsvSource({
        "401, Unauthorized, denied, OCR_PROVIDER_AUTH_FAILED, ERROR",
        "403, Forbidden, denied, OCR_PROVIDER_AUTH_FAILED, ERROR",
        "403, 403, Out of call volume quota for this tier, OCR_RATE_LIMITED, WARN",
        "429, 429, slow down, OCR_RATE_LIMITED, WARN",
        "404, NotFound, no model, OCR_PROVIDER_ERROR, WARN",
        "500, InternalServerError, oops, OCR_PROVIDER_ERROR, WARN",
        "400, InvalidArgument, bad locale, OCR_PROVIDER_ERROR, WARN",
        "400, InvalidContent, corrupted, OCR_UNREADABLE, INFO"
    })
    void logsCauseWithoutSecrets(int status, String code, String message, String expected, String level) {
        server.handler(request -> Response.json(status, errorBody(code, message)));

        processor.process(1L);

        verify(repository).failOcr(eq(1L), eq(AzureReceiptOcrClient.PROVIDER), eq(expected), any());
        assertLogged(expected, level, "httpStatus=" + status);
    }

    @Test
    void logsTimeoutAndFailedOperation() {
        server.handler(request -> "POST".equals(request.method())
                ? new Response(202, "", Map.of("Operation-Location", server.baseUrl() + "/op"))
                : Response.json(200, "{\"status\":\"running\"}"));
        processor.process(1L);
        assertLogged("OCR_TIMEOUT", "WARN", "httpStatus=null");
    }

    private void assertLogged(String code, String level, String status) {
        ILoggingEvent event = appender.list.stream()
                .filter(candidate -> candidate.getLoggerName().equals(ReceiptOcrProcessor.class.getName()))
                .reduce((first, second) -> {
                    throw new AssertionError("실패 한 건에 로그는 한 줄이어야 한다");
                })
                .orElseThrow();
        assertEquals(Level.valueOf(level), event.getLevel());
        assertEquals("Receipt OCR failed: code=" + code + " provider=azure-prebuilt-receipt " + status + " receiptId=1",
                event.getFormattedMessage());
        for (ILoggingEvent logged : appender.list) {
            String text = logged.getFormattedMessage() + logged.getThrowableProxy();
            for (String secret : new String[] {KEY, server.baseUrl(), "127.0.0.1", "documentintelligence", BODY_MARKER,
                    "storage-key-marker", Base64.getEncoder().encodeToString(OcrMockServer.fakeJpeg())}) {
                assertFalse(text.contains(secret), () -> "로그에 비밀값이 있습니다: " + logged.getLoggerName());
            }
        }
    }

    private static String errorBody(String code, String message) {
        return "{\"error\":{\"code\":\"InvalidRequest\",\"message\":\"" + message + " " + BODY_MARKER
                + "\",\"innererror\":{\"code\":\"" + code + "\"}}}";
    }
}
