package com.ssafy.planner.external;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 영수증 OCR 공급자 경계. 구현은 `ssafy.receipt.ocr.provider`(local|clova|azure)로 고른다.
 * 결과는 후보값이며 사용자 확정 전에는 소비를 만들지 않는다(FR-REC-03).
 */
public interface ReceiptOcrClient {
    /** `confidence` 맵의 키. 계약 Receipt 필드 이름과 같다. */
    String FIELD_MERCHANT_NAME = "merchantName";
    String FIELD_TRANSACTION_DATE = "transactionDate";
    String FIELD_CURRENCY = "currency";
    String FIELD_TOTAL_AMOUNT = "totalAmount";
    /** 항목 전체의 신뢰도(항목별 신뢰도 중 최솟값). */
    String FIELD_ITEMS = "items";

    /** 결과 저장 시 `receipts.ocr_provider`에 남길 이름. */
    String providerName();

    /**
     * 이 제공자가 그대로 받는 이미지 MIME 형식인지. 아니면 호출 쪽이 OCR 직전에 JPEG로 바꿔 보낸다
     * (`ReceiptOcrImageConverter`). 기본값은 모든 형식(local은 이미지를 보지 않음).
     */
    default boolean accepts(String mimeType) {
        return true;
    }

    /** 실패하면 {@link ReceiptOcrException}을 던진다. */
    OcrResult recognize(byte[] image, String mimeType);

    /** 정규화한 OCR 결과. 알 수 없는 값은 null, `confidence`는 필드별 0~1(공급자가 주지 않은 필드는 빠진다). */
    record OcrResult(
            String merchantName,
            LocalDate transactionDate,
            String currency,
            Long totalAmount,
            List<OcrItem> items,
            Map<String, Double> confidence) {

        public OcrResult {
            items = items == null ? List.of() : List.copyOf(items);
            confidence = confidence == null ? Map.of() : Map.copyOf(confidence);
        }

        public static OcrResult empty() {
            return new OcrResult(null, null, null, null, List.of(), Map.of());
        }
    }

    /** 영수증 항목 후보. `amount`는 그 줄의 합계 금액(통화 최소 단위가 아닌 영수증 표기 금액을 정수로 반올림). */
    record OcrItem(String name, BigDecimal quantity, Long amount) {
    }

    /**
     * 민감 정보 없는 안정 코드와 함께 실패를 알린다. 코드는 `receipts.ocr_error_code`에 그대로 저장된다.
     * 공급자 구현이 쓰는 코드: OCR_TIMEOUT, OCR_RATE_LIMITED, OCR_PROVIDER_AUTH_FAILED,
     * OCR_PROVIDER_ERROR, OCR_UNREADABLE, OCR_UNSUPPORTED_IMAGE. 형식 변환 실패는
     * `ReceiptOcrImageConverter.CONVERSION_FAILED`(OCR_IMAGE_CONVERSION_FAILED).
     */
    class ReceiptOcrException extends RuntimeException {
        public static final String TIMEOUT = "OCR_TIMEOUT";
        public static final String RATE_LIMITED = "OCR_RATE_LIMITED";
        public static final String AUTH_FAILED = "OCR_PROVIDER_AUTH_FAILED";
        public static final String PROVIDER_ERROR = "OCR_PROVIDER_ERROR";
        public static final String UNREADABLE = "OCR_UNREADABLE";
        public static final String UNSUPPORTED_IMAGE = "OCR_UNSUPPORTED_IMAGE";

        private final String code;
        private final Integer httpStatus;

        public ReceiptOcrException(String code) {
            this(code, null);
        }

        /** @param httpStatus 공급자가 준 HTTP 상태(운영 로그용). 응답을 받지 못했으면 null */
        public ReceiptOcrException(String code, Integer httpStatus) {
            super(code);
            this.code = code;
            this.httpStatus = httpStatus;
        }

        public Integer httpStatus() {
            return httpStatus;
        }

        public String code() {
            return code;
        }
    }
}
