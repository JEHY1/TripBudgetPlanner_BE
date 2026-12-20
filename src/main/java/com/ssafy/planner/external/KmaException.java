package com.ssafy.planner.external;

/** 기상청 호출 실패. 요청 URL에 서비스 키가 있으므로 코드만 남긴다. */
public class KmaException extends RuntimeException {
    /** 키 오류, 활용신청 안 됨, 한도 초과처럼 바로 다시 불러도 같은 실패. */
    private final boolean persistent;

    public KmaException(String code, boolean persistent) {
        super(code, null, false, false);
        this.persistent = persistent;
    }

    public String code() {
        return getMessage();
    }

    public boolean persistent() {
        return persistent;
    }
}
