package com.ssafy.planner.service;

import com.ssafy.planner.exception.ApiException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * `(시각 DESC, id DESC)` 정렬 목록의 opaque 커서. 알림·영수증 목록이 같은 형식을 쓴다.
 * 형식은 base64url(무패딩) `{epochMillis}:{id}`이며 클라이언트는 내용을 해석하지 않는다.
 */
public record TimeIdCursor(Instant at, long id) {
    public String encode() {
        String raw = at.toEpochMilli() + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.US_ASCII));
    }

    /** null 또는 빈 값이면 null(첫 페이지). 형식이 틀리면 400 `VALIDATION_ERROR`(cursor `INVALID_CURSOR`). */
    public static TimeIdCursor decodeOrNull(String cursor) {
        if (cursor == null || cursor.isEmpty()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
            String[] parts = raw.split(":");
            if (parts.length == 2) {
                return new TimeIdCursor(Instant.ofEpochMilli(Long.parseLong(parts[0])), Long.parseLong(parts[1]));
            }
        } catch (IllegalArgumentException exception) {
            // 아래에서 같은 오류로 응답한다.
        }
        throw ApiException.validation(List.of(
                RequestValues.fieldError("cursor", "INVALID_CURSOR", "커서가 올바르지 않습니다.")));
    }

    /** 알림·영수증 목록 공통 limit 범위(1~100). */
    public static void requireLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "limit", "RANGE", "limit은 1~100이어야 합니다.")));
        }
    }
}
