package com.ssafy.planner.exception;

import java.util.List;

/** Problem 응답의 선택 확장 필드 묶음. */
public record ProblemExtensions(
        List<ProblemResponse.FieldErrorDetail> errors,
        String expenseId,
        String resourceId,
        String resourceLocation,
        String invitationId) {
    public static final ProblemExtensions NONE = new ProblemExtensions(List.of(), null, null, null, null);

    public ProblemExtensions {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public static ProblemExtensions fieldErrors(List<ProblemResponse.FieldErrorDetail> errors) {
        return new ProblemExtensions(errors, null, null, null, null);
    }

    public static ProblemExtensions expense(String expenseId) {
        return new ProblemExtensions(List.of(), expenseId, null, null, null);
    }

    public static ProblemExtensions resource(String resourceId, String resourceLocation) {
        return new ProblemExtensions(List.of(), null, resourceId, resourceLocation, null);
    }

    /** 409 INVITATION_ALREADY_PENDING: 이미 있는 대기 중 초대(결정 D48). */
    public static ProblemExtensions invitation(String invitationId) {
        return new ProblemExtensions(List.of(), null, null, null, invitationId);
    }
}
