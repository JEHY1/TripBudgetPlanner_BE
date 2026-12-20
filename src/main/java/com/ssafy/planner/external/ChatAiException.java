package com.ssafy.planner.external;

/** AI 호출 실패. 요청과 응답 본문은 대화 내용이므로 메시지나 원인으로 남기지 않는다. */
public class ChatAiException extends RuntimeException {
    public enum Kind {
        /** 연결하지 못했거나 AI 서비스가 오류 상태로 거절했다. */
        REFUSED,
        TIMEOUT,
        /** 응답은 왔지만 쓸 수 없다. */
        INVALID_RESPONSE
    }

    private final Kind kind;
    private final String code;

    public ChatAiException(Kind kind, String code) {
        super("AI call failed: " + code, null, false, false);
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
