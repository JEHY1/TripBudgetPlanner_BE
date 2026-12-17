package com.ssafy.planner.exception;

import java.net.URI;

public record ProblemResponse(
        URI type,
        String title,
        int status,
        String detail,
        String instance,
        String code,
        String traceId) {
    public static ProblemResponse of(
            int status,
            String title,
            String detail,
            String instance,
            String code) {
        return new ProblemResponse(
                URI.create("about:blank"),
                title,
                status,
                detail,
                instance,
                code,
                java.util.UUID.randomUUID().toString());
    }
}
