package com.ssafy.planner.exception;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final String title;
    private final long retryAfterSeconds;
    private final ProblemExtensions extensions;

    private ApiException(
            HttpStatus status,
            String code,
            String title,
            String detail,
            long retryAfterSeconds) {
        this(status, code, title, detail, retryAfterSeconds, ProblemExtensions.NONE);
    }

    private ApiException(
            HttpStatus status,
            String code,
            String title,
            String detail,
            long retryAfterSeconds,
            ProblemExtensions extensions) {
        super(detail);
        this.status = status;
        this.code = code;
        this.title = title;
        this.retryAfterSeconds = retryAfterSeconds;
        this.extensions = extensions;
    }

    public static ApiException badRequest(String code, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, "Invalid request", detail, 0);
    }

    /** 400 VALIDATION_ERROR와 필드 단위 오류(errors[]). */
    public static ApiException validation(java.util.List<ProblemResponse.FieldErrorDetail> errors) {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Invalid request",
                "요청 값을 확인해 주세요.",
                0,
                ProblemExtensions.fieldErrors(errors));
    }

    public static ApiException fileTooLarge() {
        return new ApiException(
                HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Content too large", "파일은 10MiB 이하여야 합니다.", 0);
    }

    /** 413 IMAGE_DIMENSIONS_TOO_LARGE: 파일 용량은 괜찮지만 펼치면 너무 큰 사진(용량 초과 FILE_TOO_LARGE와 구분). */
    public static ApiException imageDimensionsTooLarge() {
        return new ApiException(
                HttpStatus.CONTENT_TOO_LARGE,
                "IMAGE_DIMENSIONS_TOO_LARGE",
                "Image dimensions too large",
                "사진 크기(가로 x 세로)가 너무 큽니다. 4,000만 화소 이하, 한 변 65,535픽셀 이하로 줄여 주세요.",
                0);
    }

    public static ApiException unsupportedMediaType() {
        return new ApiException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "UNSUPPORTED_MEDIA_TYPE",
                "Unsupported media type",
                "JPEG, PNG, WebP 이미지만 올릴 수 있습니다.",
                0);
    }

    public static ApiException gone(String code, String detail) {
        return new ApiException(HttpStatus.GONE, code, "Gone", detail, 0);
    }

    public static ApiException tripCompleted() {
        return conflict("TRIP_COMPLETED", "완료한 여행은 재개한 뒤 수정할 수 있습니다.");
    }

    public static ApiException conflict(String code, String detail) {
        return new ApiException(HttpStatus.CONFLICT, code, "Conflict", detail, 0);
    }

    /** 409 IDEMPOTENCY_RESULT_EXPIRED: 기존 결과 리소스 참조를 함께 돌려준다. */
    public static ApiException idempotencyResultExpired(String resourceId, String resourceLocation) {
        return new ApiException(
                HttpStatus.CONFLICT,
                "IDEMPOTENCY_RESULT_EXPIRED",
                "Conflict",
                "요청 결과 재생 기간이 만료되었습니다.",
                0,
                ProblemExtensions.resource(resourceId, resourceLocation));
    }

    /** 409 RECEIPT_ALREADY_CONFIRMED: 이미 생성된 소비 ID를 함께 돌려준다. */
    public static ApiException receiptAlreadyConfirmed(String expenseId) {
        return new ApiException(
                HttpStatus.CONFLICT,
                "RECEIPT_ALREADY_CONFIRMED",
                "Conflict",
                "이미 확정한 영수증입니다.",
                0,
                ProblemExtensions.expense(expenseId));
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

    /** 일반 API 요청 제한 초과(429 RATE_LIMITED + Retry-After). */
    public static ApiException rateLimited(long retryAfterSeconds, String detail) {
        return new ApiException(
                HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests", detail, retryAfterSeconds);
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

    public ProblemExtensions extensions() {
        return extensions;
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

    /** 404 IDEMPOTENCY_OPERATION_NOT_FOUND: 인증 사용자 소유의 멱등성 기록이 없다(다른 사용자 키 포함). */
    public static ApiException idempotencyOperationNotFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                "IDEMPOTENCY_OPERATION_NOT_FOUND",
                "Not found",
                "요청 기록을 찾을 수 없습니다.",
                0);
    }

    /** 503 WEB_PUSH_UNAVAILABLE: 서버에 VAPID 키가 없거나 웹 푸시 발송이 꺼져 있다. */
    public static ApiException webPushUnavailable() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "WEB_PUSH_UNAVAILABLE",
                "Service unavailable",
                "웹 푸시를 지금 사용할 수 없습니다.",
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
