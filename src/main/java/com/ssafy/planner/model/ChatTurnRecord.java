package com.ssafy.planner.model;

import java.time.Instant;

/** 질문 하나와 답변. places, notices, sources는 저장된 JSON 문자열 그대로다. */
public record ChatTurnRecord(
        long id,
        Long conversationId,
        byte[] requestFingerprint,
        String state,
        String errorCode,
        String question,
        String answer,
        String places,
        String notices,
        String sources,
        Instant createdAt) {
}
