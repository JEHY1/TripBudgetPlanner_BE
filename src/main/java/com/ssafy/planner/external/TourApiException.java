package com.ssafy.planner.external;

/**
 * TourAPI 호출 실패. 메시지에는 서비스 키나 요청 URL을 넣지 않는다.
 */
public class TourApiException extends RuntimeException {
    /** 실패를 어떻게 다룰지 나눈다. */
    public enum Kind {
        /** timeout, 연결 오류, 429, 5xx, 일시 오류 코드. 제한 횟수 안에서 재시도한다. */
        RETRYABLE,
        /** 잘못된 요청 등. 재시도하지 않고 해당 범위를 실패로 둔다. */
        NON_RETRYABLE,
        /** 인증 실패·키 만료·일일 호출 한도 초과. 이번 실행의 남은 호출을 모두 멈춘다. */
        ABORT_RUN
    }

    /** 글이어야 할 칸이 배열이나 객체다. */
    public static final String UNEXPECTED_FIELD = "UNEXPECTED_FIELD";

    private final Kind kind;
    private final String code;

    public TourApiException(Kind kind, String code) {
        super(kind + ":" + code);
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
