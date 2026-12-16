package com.ssafy.planner.auth;

import org.springframework.http.HttpStatus;

class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final String title;
    private final long retryAfterSeconds;

    private ApiException(
            HttpStatus status,
            String code,
            String title,
            String detail,
            long retryAfterSeconds) {
        super(detail);
        this.status = status;
        this.code = code;
        this.title = title;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    static ApiException badRequest(String code, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, "Invalid request", detail, 0);
    }

    static ApiException conflict(String code, String detail) {
        return new ApiException(HttpStatus.CONFLICT, code, "Conflict", detail, 0);
    }

    static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Unauthorized", "로그인이 필요합니다.", 0);
    }

    static ApiException invalidCredentials() {
        return new ApiException(
                HttpStatus.UNAUTHORIZED,
                "INVALID_CREDENTIALS",
                "Unauthorized",
                "로그인 ID 또는 비밀번호를 확인해 주세요.",
                0);
    }

    static ApiException forbidden(String code, String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, code, "Forbidden", detail, 0);
    }

    static ApiException rateLimited(long retryAfterSeconds) {
        return new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                "RATE_LIMITED",
                "Too many requests",
                "로그인 시도 횟수를 초과했습니다. 잠시 후 다시 시도해 주세요.",
                retryAfterSeconds);
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }

    String title() {
        return title;
    }

    long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
