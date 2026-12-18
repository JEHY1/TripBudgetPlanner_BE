package com.ssafy.planner.external;

import com.ssafy.planner.config.ReceiptOcrProperties;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * NAVER CLOVA OCR Document 영수증 모델(V2) 클라이언트. 요청 한 번에 이미지 한 장을 base64 JSON으로 보낸다.
 * 시크릿·이미지·응답 본문은 예외 메시지나 로그에 넣지 않는다(NFR-SEC-01).
 *
 * @see <a href="https://api.ncloud-docs.com/docs/ai-application-service-ocr-ocrdocumentocr-receipt">영수증 API</a>
 */
public class ClovaReceiptOcrClient implements ReceiptOcrClient {
    public static final String PROVIDER = "clova-receipt";
    /** 400으로 오지만 호출 한도 초과를 뜻하는 CLOVA 오류 코드(0023 호출 수 한도, 0025 rate limit). */
    private static final Set<String> RATE_LIMIT_CODES = Set.of("0023", "0025");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final URI invokeUri;
    private final String secret;
    private final Duration timeout;
    private final long minIntervalNanos;
    private long nextCallAt = Long.MIN_VALUE;

    public ClovaReceiptOcrClient(HttpClient httpClient, ReceiptOcrProperties properties, ObjectMapper objectMapper) {
        ReceiptOcrProperties.Clova clova = properties.getClova();
        if (!clova.isConfigured()) {
            throw new IllegalStateException("CLOVA OCR invoke URL and secret must be set (CLOVA_OCR_INVOKE_URL, CLOVA_OCR_SECRET).");
        }
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.invokeUri = URI.create(clova.getInvokeUrl().strip());
        this.secret = clova.getSecret().strip();
        this.timeout = properties.getTimeout();
        this.minIntervalNanos = clova.getMinInterval() == null ? 0 : clova.getMinInterval().toNanos();
    }

    @Override
    public String providerName() {
        return PROVIDER;
    }

    /** JPEG·PNG만 받는다. WebP 등은 처리기가 JPEG로 바꿔 보낸다. */
    @Override
    public boolean accepts(String mimeType) {
        return OcrValues.imageFormat(mimeType) != null;
    }

    @Override
    public OcrResult recognize(byte[] image, String mimeType) {
        String format = OcrValues.imageFormat(mimeType);
        if (format == null) {
            // 영수증 모델은 jpg/jpeg/png(및 단일 페이지 pdf/tiff)만 받는다. WebP는 처리기가 미리 JPEG로 바꾼다.
            throw new ReceiptOcrException(ReceiptOcrException.UNSUPPORTED_IMAGE);
        }
        HttpRequest request = HttpRequest.newBuilder(invokeUri)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("X-OCR-SECRET", secret)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(image, format), StandardCharsets.UTF_8))
                .build();
        awaitRateLimit();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        } catch (IOException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.PROVIDER_ERROR);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        }
        int status = response.statusCode();
        if (status != 200) {
            throw new ReceiptOcrException(errorCode(status, response.body()), status);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(response.body());
        } catch (JacksonException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.PROVIDER_ERROR);
        }
        return map(root);
    }

    private String requestBody(byte[] image, String format) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("version", "V2");
        body.put("requestId", UUID.randomUUID().toString());
        body.put("timestamp", System.currentTimeMillis());
        ObjectNode imageNode = body.putArray("images").addObject();
        imageNode.put("format", format);
        imageNode.put("name", "receipt");
        imageNode.put("data", Base64.getEncoder().encodeToString(image));
        return objectMapper.writeValueAsString(body);
    }

    /** 계정당 권장 1 TPS. 이 인스턴스를 거치는 호출 사이에 최소 간격을 둔다(OCR 처리 스레드 2개가 공유). */
    private void awaitRateLimit() {
        if (minIntervalNanos <= 0) {
            return;
        }
        long waitNanos;
        synchronized (this) {
            long now = System.nanoTime();
            long start = nextCallAt == Long.MIN_VALUE ? now : Math.max(now, nextCallAt);
            nextCallAt = start + minIntervalNanos;
            waitNanos = start - now;
        }
        if (waitNanos > 0) {
            try {
                Thread.sleep(Duration.ofNanos(waitNanos));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
            }
        }
    }

    private String errorCode(int status, String body) {
        if (status == 429) {
            return ReceiptOcrException.RATE_LIMITED;
        }
        if (status == 401 || status == 403) {
            return ReceiptOcrException.AUTH_FAILED;
        }
        String code = null;
        try {
            code = OcrValues.text(objectMapper.readTree(body == null ? "" : body), "code");
        } catch (JacksonException ignored) {
            // 본문이 JSON이 아니면 HTTP 상태로만 판단한다.
        }
        if (code != null && RATE_LIMIT_CODES.contains(code)) {
            return ReceiptOcrException.RATE_LIMITED;
        }
        if ("0002".equals(code)) {
            return ReceiptOcrException.AUTH_FAILED;
        }
        return ReceiptOcrException.PROVIDER_ERROR;
    }

    /** 영수증 V2 응답 본문을 정규화한다. 이미지 단위 실패(inferResult != SUCCESS)는 OCR_UNREADABLE. */
    static OcrResult map(JsonNode root) {
        JsonNode image = root.path("images").path(0);
        if (!"SUCCESS".equals(OcrValues.text(image, "inferResult"))) {
            throw new ReceiptOcrException(ReceiptOcrException.UNREADABLE);
        }
        JsonNode receipt = image.path("receipt");
        JsonNode result = receipt.path("result");
        Map<String, Double> confidence = new LinkedHashMap<>();

        JsonNode nameField = result.path("storeInfo").path("name");
        String merchantName = formattedValueOrText(nameField);
        if (merchantName != null) {
            OcrValues.putConfidence(confidence, FIELD_MERCHANT_NAME, nameField.get("confidenceScore"));
        }

        JsonNode dateField = result.path("paymentInfo").path("date");
        JsonNode formattedDate = dateField.path("formatted");
        LocalDate transactionDate = OcrValues.date(
                OcrValues.text(formattedDate, "year"),
                OcrValues.text(formattedDate, "month"),
                OcrValues.text(formattedDate, "day"));
        if (transactionDate != null) {
            OcrValues.putConfidence(confidence, FIELD_TRANSACTION_DATE, dateField.get("confidenceScore"));
        }

        JsonNode totalField = result.path("totalPrice").path("price");
        Long totalAmount = OcrValues.amount(formattedValueOrText(totalField));
        if (totalAmount != null) {
            OcrValues.putConfidence(confidence, FIELD_TOTAL_AMOUNT, totalField.get("confidenceScore"));
        }

        List<OcrItem> items = new ArrayList<>();
        Double itemsConfidence = null;
        for (JsonNode subResult : result.path("subResults")) {
            for (JsonNode item : subResult.path("items")) {
                String name = formattedValueOrText(item.path("name"));
                BigDecimal quantity = OcrValues.decimal(formattedValueOrText(item.path("count")));
                JsonNode priceField = item.path("price").path("price");
                Long amount = OcrValues.amount(formattedValueOrText(priceField));
                if (name == null && amount == null) {
                    continue;
                }
                items.add(new OcrItem(name, quantity, amount));
                JsonNode score = item.path("name").get("confidenceScore");
                if (score != null && score.isNumber()) {
                    itemsConfidence = itemsConfidence == null ? score.asDouble() : Math.min(itemsConfidence, score.asDouble());
                }
            }
        }
        if (!items.isEmpty() && itemsConfidence != null && itemsConfidence >= 0 && itemsConfidence <= 1) {
            confidence.put(FIELD_ITEMS, itemsConfidence);
        }

        // 영수증 모델은 통화를 주지 않는다. 추정 언어가 ko이고 금액이 있으면 KRW로 본다(신뢰도는 넣지 않음 → 검토 대상).
        String language = OcrValues.text(receipt.path("meta"), "estimatedLanguage");
        String currency = totalAmount != null && (language == null || "ko".equals(language)) ? "KRW" : null;

        return new OcrResult(merchantName, transactionDate, currency, totalAmount, items, confidence);
    }

    private static String formattedValueOrText(JsonNode field) {
        String formatted = OcrValues.text(field.path("formatted"), "value");
        return formatted != null ? formatted : OcrValues.text(field, "text");
    }
}
