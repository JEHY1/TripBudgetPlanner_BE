package com.ssafy.planner.exception;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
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

    public static ApiException badRequest(String code, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, "Invalid request", detail, 0);
    }

    public static ApiException conflict(String code, String detail) {
        return new ApiException(HttpStatus.CONFLICT, code, "Conflict", detail, 0);
    }

    public static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Unauthorized", "로그인이 필요합니다.", 0);
    }

    public static ApiException invalidCredentials() {
        return new ApiException(
                HttpStatus.UNAUTHORIZED,
                "INVALID_CREDENTIALS",
                "Unauthorized",
                "로그인 ID 또는 비밀번호를 확인해 주세요.",
                0);
    }

    public static ApiException forbidden(String code, String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, code, "Forbidden", detail, 0);
    }

    public static ApiException rateLimited(long retryAfterSeconds) {
        return new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                "RATE_LIMITED",
                "Too many requests",
                "로그인 시도 횟수를 초과했습니다. 잠시 후 다시 시도해 주세요.",
                retryAfterSeconds);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String title() {
        return title;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static ApiException preconditionRequired() {
        return new ApiException(
                HttpStatus.PRECONDITION_REQUIRED,
                "PRECONDITION_REQUIRED",
                "Precondition required",
                "최신 리소스 버전을 나타내는 If-Match 헤더가 필요합니다.",
                0);
    }

    public static ApiException preconditionFailed() {
        return new ApiException(
                HttpStatus.PRECONDITION_FAILED,
                "VERSION_CONFLICT",
                "Precondition failed",
                "리소스가 변경되었습니다. 최신 정보를 다시 불러와 주세요.",
                0);
    }

    public static ApiException notFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "RESOURCE_NOT_FOUND",
                "Not found",
                "요청한 리소스를 찾을 수 없습니다.",
                0);
    }
}
