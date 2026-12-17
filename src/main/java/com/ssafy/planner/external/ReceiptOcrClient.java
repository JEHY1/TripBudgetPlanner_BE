package com.ssafy.planner.external;

import java.time.LocalDate;
import java.util.Map;

/**
 * 영수증 OCR 공급자 경계. 실제 공급자(키 필요) 구현은 공급자 결정 뒤 추가한다.
 * 결과는 후보값이며 사용자 확정 전에는 소비를 만들지 않는다(FR-REC-03).
 */
public interface ReceiptOcrClient {
    /** 결과 저장 시 `receipts.ocr_provider`에 남길 이름. */
    String providerName();

    /** 실패하면 {@link ReceiptOcrException}을 던진다. */
    OcrResult recognize(byte[] image, String mimeType);

    /** 정규화한 OCR 결과. 알 수 없는 값은 null, `confidence`는 필드별 0~1. */
    record OcrResult(
            String merchantName,
            LocalDate transactionDate,
            String currency,
            Long totalAmount,
            Map<String, Double> confidence) {
    }

    /** 민감 정보 없는 안정 코드와 함께 실패를 알린다. */
    class ReceiptOcrException extends RuntimeException {
        private final String code;

        public ReceiptOcrException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
