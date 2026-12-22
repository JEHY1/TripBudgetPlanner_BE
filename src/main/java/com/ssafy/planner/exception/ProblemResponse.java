package com.ssafy.planner.exception;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.util.List;

/**
 * RFC 9457 Problem Details. 확장 필드(errors, expenseId, resourceId, resourceLocation, invitationId)는
 * 해당 오류 코드에서만 값이 있고, 값이 없으면 응답에서 생략한다.
 */
public record ProblemResponse(
        URI type,
        String title,
        int status,
        String detail,
        String instance,
        String code,
        String traceId,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<FieldErrorDetail> errors,
        @JsonInclude(JsonInclude.Include.NON_NULL) String expenseId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String resourceId,
        @JsonInclude(JsonInclude.Include.NON_NULL) String resourceLocation,
        @JsonInclude(JsonInclude.Include.NON_NULL) String invitationId) {
    public static ProblemResponse of(
            int status,
            String title,
            String detail,
            String instance,
            String code) {
        return of(status, title, detail, instance, code, ProblemExtensions.NONE);
    }

    public static ProblemResponse of(
            int status,
            String title,
            String detail,
            String instance,
            String code,
            ProblemExtensions extensions) {
        return new ProblemResponse(
                URI.create("about:blank"),
                title,
                status,
                detail,
                instance,
                code,
                java.util.UUID.randomUUID().toString(),
                extensions.errors().isEmpty() ? null : extensions.errors(),
                extensions.expenseId(),
                extensions.resourceId(),
                extensions.resourceLocation(),
                extensions.invitationId());
    }

    public record FieldErrorDetail(String field, String code, String message) {
    }
}
