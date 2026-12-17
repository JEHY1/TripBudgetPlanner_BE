package com.ssafy.planner.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * openapi `PushSubscriptionCreate`. 브라우저 {@code PushSubscription.toJSON()} 모양 그대로 받는다.
 * 형식 검사는 Bean Validation, 키 길이·곡선·허용 호스트 검사는 서비스가 한다.
 */
public record PushSubscriptionRequest(
        @NotBlank @Size(max = 2048) String endpoint,
        @NotNull @Valid Keys keys,
        @PositiveOrZero Long expirationTime) {

    public record Keys(
            @NotBlank @Size(max = 128) @Pattern(regexp = BASE64URL) String p256dh,
            @NotBlank @Size(max = 64) @Pattern(regexp = BASE64URL) String auth) {
    }

    /** base64url(패딩 허용). 일부 브라우저 polyfill이 표준 base64를 보내므로 +, /도 받는다. */
    static final String BASE64URL = "^[A-Za-z0-9_\\-+/]+={0,2}$";

    @Override
    public String toString() {
        return "PushSubscriptionRequest[redacted]";
    }
}
