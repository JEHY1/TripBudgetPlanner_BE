package com.ssafy.planner.service;

import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.external.ReceiptOcrClient;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptRepository;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 영수증 OCR 비동기 처리. 업로드·재시도 트랜잭션이 커밋된 뒤 실행한다.
 * 상태 전이는 조건부 UPDATE라서 그 사이 취소·만료된 영수증은 덮어쓰지 않는다.
 */
@Component
public class ReceiptOcrProcessor {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptOcrProcessor.class);

    /** receipts.merchant_name VARCHAR(200). 공급자가 긴 문자열을 주어도 저장이 실패하지 않게 자른다. */
    private static final int MERCHANT_NAME_MAX_LENGTH = 200;

    private final ReceiptRepository repository;
    private final ReceiptImageStorage storage;
    private final ReceiptOcrClient ocrClient;
    private final ReceiptOcrImageConverter imageConverter;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "receipt-ocr");
        thread.setDaemon(true);
        return thread;
    });

    ReceiptOcrProcessor(
            ReceiptRepository repository,
            ReceiptImageStorage storage,
            ReceiptOcrClient ocrClient,
            ReceiptOcrImageConverter imageConverter,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.storage = storage;
        this.ocrClient = ocrClient;
        this.imageConverter = imageConverter;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** 현재 트랜잭션이 커밋되면 OCR을 시작한다. 트랜잭션 밖이면 바로 시작한다. */
    public void startAfterCommit(long receiptId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executor.execute(() -> process(receiptId));
                }
            });
        } else {
            executor.execute(() -> process(receiptId));
        }
    }

    void process(long receiptId) {
        try {
            repository.transition(receiptId, "UPLOADED", "PROCESSING");
            Optional<ReceiptRecord> receipt = repository.findById(receiptId)
                    .filter(row -> "PROCESSING".equals(row.status()));
            if (receipt.isEmpty()) {
                return;
            }
            Optional<byte[]> image = receipt.get().imageDeletedAt() == null
                    ? storage.read(receipt.get().storageKey())
                    : Optional.empty();
            if (image.isEmpty()) {
                LOGGER.warn("Receipt image is not available for OCR: receiptId={}", receiptId);
                repository.failOcr(receiptId, ocrClient.providerName(), "IMAGE_NOT_AVAILABLE", clock.instant());
                return;
            }
            // 저장 원본은 그대로 두고 OCR 입력만 바꾼다. 변환 실패는 아래 ReceiptOcrException 처리로 FAILED가 된다.
            ReceiptOcrImageConverter.OcrImage ocrImage =
                    imageConverter.prepare(image.get(), receipt.get().mimeType(), ocrClient::accepts);
            ReceiptOcrClient.OcrResult result = ocrClient.recognize(ocrImage.bytes(), ocrImage.mimeType());
            Map<String, Double> confidence = result.confidence() == null ? Map.of() : result.confidence();
            // 원시 응답은 저장하지 않고 정규화한 항목만 남긴다(데이터 모델 3.6). 계약 응답에는 아직 노출하지 않는다.
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("provider", ocrClient.providerName());
            if (result.items() != null && !result.items().isEmpty()) {
                payload.put("items", result.items());
            }
            repository.completeOcr(
                    receiptId,
                    ocrClient.providerName(),
                    truncate(result.merchantName(), MERCHANT_NAME_MAX_LENGTH),
                    result.transactionDate(),
                    result.currency(),
                    result.totalAmount(),
                    toJson(payload),
                    confidence.isEmpty() ? null : toJson(confidence),
                    clock.instant());
        } catch (ReceiptOcrClient.ReceiptOcrException exception) {
            logFailure(receiptId, exception);
            repository.failOcr(receiptId, ocrClient.providerName(), exception.code(), clock.instant());
        } catch (RuntimeException exception) {
            LOGGER.error("Receipt OCR failed for receipt {}: {}", receiptId, exception.getClass().getName());
            repository.failOcr(receiptId, ocrClient.providerName(), "OCR_INTERNAL_ERROR", clock.instant());
        }
    }

    /**
     * 운영자가 원인을 알 수 있게 안정 코드와 공급자 HTTP 상태만 남긴다. 예외 객체, 키, 엔드포인트, 이미지,
     * 응답 본문은 남기지 않는다(NFR-SEC-01). 설정을 고쳐야 풀리는 인증 실패만 ERROR다.
     */
    private void logFailure(long receiptId, ReceiptOcrClient.ReceiptOcrException exception) {
        Level level = switch (exception.code()) {
            case ReceiptOcrClient.ReceiptOcrException.AUTH_FAILED -> Level.ERROR;
            case ReceiptOcrClient.ReceiptOcrException.RATE_LIMITED,
                    ReceiptOcrClient.ReceiptOcrException.PROVIDER_ERROR,
                    ReceiptOcrClient.ReceiptOcrException.TIMEOUT -> Level.WARN;
            default -> Level.INFO;
        };
        LOGGER.atLevel(level).log("Receipt OCR failed: code={} provider={} httpStatus={} receiptId={}",
                exception.code(), ocrClient.providerName(), exception.httpStatus(), receiptId);
    }

    private static String truncate(String value, int maxCodePoints) {
        if (value == null || value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("OCR payload could not be serialized.", exception);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
