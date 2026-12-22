package com.ssafy.planner.external;

/** TAGO 호출 실패. 요청 주소에 서비스 키가 있으므로 원인 예외 없이 코드만 남긴다. */
public class TransportApiException extends RuntimeException {
    public enum Kind {
        /** 초당 허용량 초과(23, HTTP 429). 잠시 뒤 다시 부르면 된다. */
        RATE_LIMITED,
        /** 제공처나 우리의 하루 한도 초과(22 등). */
        QUOTA,
        /** 키 없음, 키 오류, 활용신청 안 됨. */
        AUTH,
        /** 시간 초과, 연결 실패, 제공처 오류. */
        TEMPORARY
    }

    private final Kind kind;

    public TransportApiException(Kind kind, String code) {
        super(code, null, false, false);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public String code() {
        return getMessage();
    }
}
