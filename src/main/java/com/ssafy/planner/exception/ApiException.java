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

    /** 403 TRIP_PERMISSION_DENIED: 여행 멤버지만 그 작업은 여행을 만든 사람(또는 리소스를 만든 사람)만 할 수 있다(결정 D48). */
    public static ApiException tripPermissionDenied() {
        return forbidden("TRIP_PERMISSION_DENIED", "여행을 만든 사람만 할 수 있습니다.");
    }

    /** 409 OWNER_CANNOT_LEAVE: 여행을 만든 사람은 나가거나 자기를 내보낼 수 없다(결정 D48). */
    public static ApiException ownerCannotLeave() {
        return conflict("OWNER_CANNOT_LEAVE", "여행을 만든 사람은 나갈 수 없습니다.");
    }

    /** 404 USER_NOT_FOUND: 초대할 아이디가 없다. 없는 아이디와 탈퇴한 아이디를 구분하지 않는다(결정 D48). */
    public static ApiException userNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Not found", "그 아이디의 사용자를 찾을 수 없습니다.", 0);
    }

    /** 404 INVITATION_NOT_FOUND: 없는 초대 링크. */
    public static ApiException invitationNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "INVITATION_NOT_FOUND", "Not found", "초대 링크를 찾을 수 없습니다.", 0);
    }

    public static ApiException cannotInviteSelf() {
        return badRequest("CANNOT_INVITE_SELF", "자기 자신은 초대할 수 없습니다.");
    }

    public static ApiException alreadyMember() {
        return conflict("ALREADY_MEMBER", "이미 함께하는 사람입니다.");
    }

    public static ApiException invitationAlreadyPending(String invitationId) {
        return new ApiException(HttpStatus.CONFLICT, "INVITATION_ALREADY_PENDING", "Conflict",
                "이미 보낸 초대가 기다리고 있습니다.", 0, ProblemExtensions.invitation(invitationId));
    }

    /** 409 TRIP_MEMBER_LIMIT: 만든 사람, 멤버, 대기 중 초대를 합쳐 최대 인원이다. */
    public static ApiException tripMemberLimit() {
        return conflict("TRIP_MEMBER_LIMIT", "함께할 수 있는 인원을 넘었습니다.");
    }

    public static ApiException invitationNotPending() {
        return conflict("INVITATION_NOT_PENDING", "이미 수락하거나 거절한 초대입니다.");
    }

    public static ApiException invitationAlreadyUsed() {
        return conflict("INVITATION_ALREADY_USED", "이미 다른 사람이 쓴 초대 링크입니다.");
    }

    public static ApiException invitationExpired() {
        return gone("INVITATION_EXPIRED", "기간이 지난 초대입니다.");
    }

    public static ApiException invitationCancelled() {
        return gone("INVITATION_CANCELLED", "취소된 초대입니다.");
    }

    /** 503 TRIP_SHARING_UNAVAILABLE: 여행 함께 쓰기가 꺼져 있다(결정 D48). */
    public static ApiException tripSharingUnavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRIP_SHARING_UNAVAILABLE", "Service unavailable",
                "지금은 여행 함께하기를 사용할 수 없습니다.", 0);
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

    public static ApiException validation(String field, String code, String message) {
        return validation(java.util.List.of(new ProblemResponse.FieldErrorDetail(field, code, message)));
    }

    /** 503 CHAT_UNAVAILABLE: AI 키가 없거나 챗봇을 껐다. */
    public static ApiException chatUnavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_UNAVAILABLE", "Service unavailable",
                "여행 도우미를 지금 사용할 수 없습니다.", 0);
    }

    /** 503 CHAT_BUSY: 동시에 처리할 수 있는 질문 수를 넘었다. 하루 횟수에 세지 않는다. */
    public static ApiException chatBusy() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_BUSY", "Service unavailable",
                "질문이 많아 지금 답할 수 없습니다. 잠시 후 다시 시도해 주세요.", 5);
    }

    /** 409 CHAT_IN_PROGRESS: 같은 사용자의 다른 질문에 답하는 중이다. */
    public static ApiException chatInProgress() {
        return conflict("CHAT_IN_PROGRESS", "앞 질문에 답하는 중입니다. 답변이 끝난 뒤 다시 보내 주세요.");
    }

    /** 409 CHAT_TRIP_MISMATCH: 보낸 대화가 고른 여행의 대화가 아니다(결정 D43). */
    public static ApiException chatTripMismatch() {
        return conflict("CHAT_TRIP_MISMATCH", "다른 여행의 대화입니다. 지금 고른 여행의 대화를 다시 불러와 주세요.");
    }

    /** 409 IDEMPOTENCY_IN_PROGRESS: 같은 키의 질문을 처리하는 중이다. */
    public static ApiException chatSameRequestInProgress() {
        return new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_IN_PROGRESS", "Conflict",
                "같은 요청을 처리하고 있습니다. 잠시 후 다시 시도해 주세요.", 2);
    }

    /** 429 CHAT_DAILY_LIMIT_EXCEEDED: 이 사용자의 오늘 질문 수를 다 썼다. */
    public static ApiException chatDailyLimitExceeded(long retryAfterSeconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "CHAT_DAILY_LIMIT_EXCEEDED", "Too many requests",
                "오늘 물어볼 수 있는 횟수를 모두 썼습니다. 내일 다시 이용해 주세요.", retryAfterSeconds);
    }

    /** 429 CHAT_SERVICE_LIMIT_EXCEEDED: 서비스 전체의 오늘 질문 수를 다 썼다. */
    public static ApiException chatServiceLimitExceeded(long retryAfterSeconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "CHAT_SERVICE_LIMIT_EXCEEDED", "Too many requests",
                "오늘은 여행 도우미 이용이 많아 더 답할 수 없습니다. 내일 다시 이용해 주세요.", retryAfterSeconds);
    }

    /**
     * 404 RESOURCE_NOT_FOUND와 함께 어느 ID인지 {@code errors[].field}(conversationId, tripId)로 알린다.
     * 없는 것, 지운 것, 다른 사용자의 것은 구분하지 않는다.
     */
    public static ApiException chatNotFound(String field) {
        return new ApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "Not found",
                "요청한 리소스를 찾을 수 없습니다.", 0,
                ProblemExtensions.fieldErrors(java.util.List.of(new ProblemResponse.FieldErrorDetail(
                        field, "NOT_FOUND", "찾을 수 없습니다."))));
    }

    /** 502 CHAT_AI_ERROR. */
    public static ApiException chatAiError() {
        return new ApiException(HttpStatus.BAD_GATEWAY, "CHAT_AI_ERROR", "Bad gateway",
                "답변을 만들지 못했습니다. 잠시 후 다시 물어봐 주세요.", 0);
    }

    /** 504 CHAT_TIMEOUT. */
    public static ApiException chatTimeout() {
        return new ApiException(HttpStatus.GATEWAY_TIMEOUT, "CHAT_TIMEOUT", "Gateway timeout",
                "답변이 너무 오래 걸려 멈췄습니다. 다시 물어봐 주세요.", 0);
    }

    /** 503 PRICE_SOURCE_UNAVAILABLE: 운임 조회를 껐거나 키가 없고 보여 줄 저장 값도 없다. */
    public static ApiException priceSourceUnavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "PRICE_SOURCE_UNAVAILABLE", "Service unavailable",
                "지금은 요금을 조회할 수 없습니다. 예매처에서 확인한 금액을 직접 넣어 주세요.", 0);
    }

    /** 502 PRICE_SOURCE_ERROR: 제공처 장애이고 보여 줄 저장 값이 없다. */
    public static ApiException priceSourceError() {
        return new ApiException(HttpStatus.BAD_GATEWAY, "PRICE_SOURCE_ERROR", "Bad gateway",
                "운임을 불러오지 못했습니다. 잠시 후 다시 시도하거나 금액을 직접 넣어 주세요.", 0);
    }

    /** 429 PRICE_SOURCE_LIMIT_EXCEEDED: 하루 외부 조회 몫을 다 썼고 보여 줄 저장 값이 없다. */
    public static ApiException priceSourceLimitExceeded(long retryAfterSeconds) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "PRICE_SOURCE_LIMIT_EXCEEDED", "Too many requests",
                "오늘 조회할 수 있는 횟수를 모두 썼습니다. 예매처에서 확인한 금액을 직접 넣어 주세요.", retryAfterSeconds);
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
