package com.ssafy.planner.external;

import com.ssafy.planner.config.ReceiptOcrProperties;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Azure AI Document Intelligence `prebuilt-receipt`(REST v4.0, api-version 2024-11-30) 클라이언트.
 * 분석 요청(POST, 202 + Operation-Location) 뒤 결과를 조회(GET)한다. 전체 시간은 `timeout`을 넘지 않는다.
 * 키·이미지·응답 본문은 예외 메시지나 로그에 넣지 않는다(NFR-SEC-01).
 *
 * @see <a href="https://learn.microsoft.com/en-us/azure/ai-services/document-intelligence/prebuilt/receipt">Receipt model</a>
 */
public class AzureReceiptOcrClient implements ReceiptOcrClient {
    public static final String PROVIDER = "azure-prebuilt-receipt";
    /**
     * 이미지가 원인인 오류 코드(error.innererror.code 또는 실패한 분석의 error.details[].code).
     * @see <a href="https://learn.microsoft.com/en-us/azure/ai-services/document-intelligence/how-to-guides/resolve-errors">Error guide</a>
     */
    private static final Set<String> IMAGE_ERROR_CODES =
            Set.of("InvalidContent", "InvalidContentDimensions", "InvalidContentLength", "UnsupportedContent");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final URI analyzeUri;
    private final String key;
    private final Duration timeout;
    private final Duration pollInterval;

    public AzureReceiptOcrClient(HttpClient httpClient, ReceiptOcrProperties properties, ObjectMapper objectMapper) {
        ReceiptOcrProperties.Azure azure = properties.getAzure();
        if (!azure.isConfigured()) {
            throw new IllegalStateException("Azure Document Intelligence endpoint and key must be set (AZURE_DOCINTEL_ENDPOINT, AZURE_DOCINTEL_KEY).");
        }
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.key = azure.getKey().strip();
        this.timeout = properties.getTimeout();
        this.pollInterval = azure.getPollInterval();
        String endpoint = azure.getEndpoint().strip();
        if (endpoint.endsWith("/")) {
            endpoint = endpoint.substring(0, endpoint.length() - 1);
        }
        StringBuilder uri = new StringBuilder(endpoint)
                .append("/documentintelligence/documentModels/")
                .append(encode(azure.getModelId()))
                .append(":analyze?api-version=")
                .append(encode(azure.getApiVersion()));
        if (azure.getLocale() != null && !azure.getLocale().isBlank()) {
            uri.append("&locale=").append(encode(azure.getLocale().strip()));
        }
        this.analyzeUri = URI.create(uri.toString());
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
        if (OcrValues.imageFormat(mimeType) == null) {
            // prebuilt 모델 입력은 JPEG/PNG/BMP/TIFF/HEIF/PDF. WebP는 처리기가 미리 JPEG로 바꾼다.
            throw new ReceiptOcrException(ReceiptOcrException.UNSUPPORTED_IMAGE);
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        HttpResponse<String> submitted = send(HttpRequest.newBuilder(analyzeUri)
                .timeout(remaining(deadline))
                .header("Content-Type", mimeType)
                .header("Ocp-Apim-Subscription-Key", key)
                .POST(HttpRequest.BodyPublishers.ofByteArray(image))
                .build());
        if (submitted.statusCode() != 202) {
            throw new ReceiptOcrException(errorCode(submitted), submitted.statusCode());
        }
        Optional<String> operationLocation = submitted.headers().firstValue("Operation-Location");
        if (operationLocation.isEmpty()) {
            throw new ReceiptOcrException(ReceiptOcrException.PROVIDER_ERROR, submitted.statusCode());
        }
        URI resultUri = URI.create(operationLocation.get());
        Duration wait = retryAfter(submitted).orElse(pollInterval);
        while (true) {
            sleep(wait, deadline);
            HttpResponse<String> polled = send(HttpRequest.newBuilder(resultUri)
                    .timeout(remaining(deadline))
                    .header("Ocp-Apim-Subscription-Key", key)
                    .GET()
                    .build());
            if (polled.statusCode() != 200) {
                throw new ReceiptOcrException(errorCode(polled), polled.statusCode());
            }
            JsonNode root = parse(polled.body());
            String status = OcrValues.text(root, "status");
            if ("succeeded".equals(status)) {
                return map(root);
            }
            if ("failed".equals(status) || "canceled".equals(status)) {
                // 공급자 내부 오류로 끝난 분석을 사진 탓으로 돌리지 않는다.
                throw new ReceiptOcrException(isImageError(root.path("error"))
                        ? ReceiptOcrException.UNREADABLE
                        : ReceiptOcrException.PROVIDER_ERROR, polled.statusCode());
            }
            wait = retryAfter(polled).orElse(pollInterval);
        }
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        } catch (IOException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.PROVIDER_ERROR);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        }
    }

    private JsonNode parse(String body) {
        try {
            return objectMapper.readTree(body);
        } catch (JacksonException exception) {
            throw new ReceiptOcrException(ReceiptOcrException.PROVIDER_ERROR);
        }
    }

    private static Duration remaining(long deadline) {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) {
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        }
        return Duration.ofNanos(nanos);
    }

    private static void sleep(Duration wait, long deadline) {
        long nanos = Math.min(wait.toNanos(), deadline - System.nanoTime());
        if (nanos <= 0) {
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        }
        try {
            Thread.sleep(Duration.ofNanos(nanos));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ReceiptOcrException(ReceiptOcrException.TIMEOUT);
        }
    }

    private static Optional<Duration> retryAfter(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After").flatMap(value -> {
            try {
                return Optional.of(Duration.ofSeconds(Long.parseLong(value.strip())));
            } catch (NumberFormatException exception) {
                return Optional.empty();
            }
        });
    }

    private String errorCode(HttpResponse<String> response) {
        return switch (response.statusCode()) {
            case 429 -> ReceiptOcrException.RATE_LIMITED;
            case 401 -> ReceiptOcrException.AUTH_FAILED;
            // 월 사용량을 다 쓴 요금제는 403과 "Out of call volume quota" 메시지로 거절한다.
            case 403 -> isQuotaExceeded(errorNode(response))
                    ? ReceiptOcrException.RATE_LIMITED
                    : ReceiptOcrException.AUTH_FAILED;
            case 415 -> ReceiptOcrException.UNSUPPORTED_IMAGE;
            case 400 -> isImageError(errorNode(response))
                    ? ReceiptOcrException.UNREADABLE
                    : ReceiptOcrException.PROVIDER_ERROR;
            default -> ReceiptOcrException.PROVIDER_ERROR;
        };
    }

    private JsonNode errorNode(HttpResponse<String> response) {
        try {
            return objectMapper.readTree(response.body() == null ? "" : response.body()).path("error");
        } catch (JacksonException exception) {
            // 본문이 JSON이 아니면 HTTP 상태로만 판단한다.
            return objectMapper.createObjectNode();
        }
    }

    private static boolean isQuotaExceeded(JsonNode error) {
        String message = OcrValues.text(error, "message");
        return message != null && message.toLowerCase(Locale.ROOT).contains("quota");
    }

    private static boolean isImageError(JsonNode error) {
        if (isImageErrorCode(error) || isImageErrorCode(error.path("innererror"))) {
            return true;
        }
        for (JsonNode detail : error.path("details")) {
            if (isImageErrorCode(detail)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isImageErrorCode(JsonNode error) {
        String code = OcrValues.text(error, "code");
        return code != null && IMAGE_ERROR_CODES.contains(code);
    }

    /** 결과 조회 응답(status=succeeded)을 정규화한다. 영수증 문서를 찾지 못하면 빈 결과(사용자 입력)로 본다. */
    static OcrResult map(JsonNode root) {
        JsonNode document = root.path("analyzeResult").path("documents").path(0);
        JsonNode fields = document.path("fields");
        if (!fields.isObject()) {
            return OcrResult.empty();
        }
        Map<String, Double> confidence = new LinkedHashMap<>();

        JsonNode merchantField = fields.path("MerchantName");
        String merchantName = OcrValues.text(merchantField, "valueString");
        if (merchantName == null) {
            merchantName = OcrValues.text(merchantField, "content");
        }
        if (merchantName != null) {
            OcrValues.putConfidence(confidence, FIELD_MERCHANT_NAME, merchantField.get("confidence"));
        }

        JsonNode dateField = fields.path("TransactionDate");
        LocalDate transactionDate = OcrValues.isoDate(OcrValues.text(dateField, "valueDate"));
        if (transactionDate != null) {
            OcrValues.putConfidence(confidence, FIELD_TRANSACTION_DATE, dateField.get("confidence"));
        }

        JsonNode totalField = fields.path("Total");
        JsonNode totalCurrency = totalField.path("valueCurrency");
        Long totalAmount = OcrValues.amount(decimal(totalCurrency.get("amount")));
        if (totalAmount == null) {
            totalAmount = OcrValues.amount(decimal(totalField.get("valueNumber")));
        }
        String currency = null;
        if (totalAmount != null) {
            OcrValues.putConfidence(confidence, FIELD_TOTAL_AMOUNT, totalField.get("confidence"));
            currency = OcrValues.currency(OcrValues.text(totalCurrency, "currencyCode"));
            if (currency != null) {
                // 통화 코드는 합계 필드에서 함께 나오므로 같은 신뢰도를 쓴다.
                OcrValues.putConfidence(confidence, FIELD_CURRENCY, totalField.get("confidence"));
            }
        }

        List<OcrItem> items = new ArrayList<>();
        Double itemsConfidence = null;
        for (JsonNode item : fields.path("Items").path("valueArray")) {
            JsonNode object = item.path("valueObject");
            String name = OcrValues.text(object.path("Description"), "valueString");
            if (name == null) {
                name = OcrValues.text(object.path("Description"), "content");
            }
            BigDecimal quantity = decimal(object.path("Quantity").get("valueNumber"));
            Long amount = OcrValues.amount(decimal(object.path("TotalPrice").path("valueCurrency").get("amount")));
            if (amount == null) {
                amount = OcrValues.amount(decimal(object.path("Price").path("valueCurrency").get("amount")));
            }
            if (name == null && amount == null) {
                continue;
            }
            items.add(new OcrItem(name, quantity, amount));
            JsonNode score = item.get("confidence");
            if (score != null && score.isNumber()) {
                itemsConfidence = itemsConfidence == null ? score.asDouble() : Math.min(itemsConfidence, score.asDouble());
            }
        }
        if (!items.isEmpty() && itemsConfidence != null && itemsConfidence >= 0 && itemsConfidence <= 1) {
            confidence.put(FIELD_ITEMS, itemsConfidence);
        }
        return new OcrResult(merchantName, transactionDate, currency, totalAmount, items, confidence);
    }

    private static BigDecimal decimal(JsonNode node) {
        return node != null && node.isNumber() ? node.decimalValue() : null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
