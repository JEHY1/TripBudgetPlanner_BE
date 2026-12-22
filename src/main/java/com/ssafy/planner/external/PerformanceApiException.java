package com.ssafy.planner.external;

/** 공연 제공처 호출 실패. 주소와 원인 예외에는 키가 있을 수 있어 짧은 코드만 갖는다. */
public class PerformanceApiException extends RuntimeException {
    public enum Kind { RATE_LIMITED, QUOTA, AUTH, TEMPORARY }

    private final Kind kind;
    private final String code;

    public PerformanceApiException(Kind kind, String code) {
        super("Performance API call failed: " + code);
        this.kind = kind;
        this.code = code;
    }

    public Kind kind() {
        return kind;
    }

    public String code() {
        return code;
    }
}
