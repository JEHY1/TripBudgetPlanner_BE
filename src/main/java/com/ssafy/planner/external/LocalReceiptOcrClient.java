package com.ssafy.planner.external;

import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발용 OCR. 외부 공급자를 부르지 않고 추출 값 없이 검토 단계로 넘긴다.
 * 가짜 값을 만들지 않으므로 사용자가 확정 화면에서 직접 입력한다.
 */
@Component
public class LocalReceiptOcrClient implements ReceiptOcrClient {
    @Override
    public String providerName() {
        return "local-noop";
    }

    @Override
    public OcrResult recognize(byte[] image, String mimeType) {
        return new OcrResult(null, null, null, null, Map.of());
    }
}
