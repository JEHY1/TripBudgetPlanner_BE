package com.ssafy.planner.service;

import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** 여러 도메인 서비스가 함께 쓰는 요청 값 해석 규칙(If-Match, ID, 금액, 날짜). */
public final class RequestValues {
    public static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern IF_MATCH = Pattern.compile("^\"([0-9]+)\"$");
    private static final Pattern DECIMAL_ID = Pattern.compile("^[0-9]+$");

    private RequestValues() {
    }

    /** If-Match 누락은 428, 형식 오류는 400 INVALID_IF_MATCH. */
    public static long parseIfMatch(String value) {
        if (value == null || value.isBlank()) {
            throw ApiException.preconditionRequired();
        }
        Matcher matcher = IF_MATCH.matcher(value.trim());
        if (!matcher.matches()) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "If-Match는 따옴표로 감싼 버전이어야 합니다.");
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "If-Match 버전 범위를 확인해 주세요.");
        }
    }

    /** 경로 ID. 형식이 틀리면 400 INVALID_ID. */
    public static long parsePathId(String value) {
        if (value != null && DECIMAL_ID.matcher(value).matches()) {
            try {
                long id = Long.parseLong(value);
                if (id > 0) {
                    return id;
                }
            } catch (NumberFormatException ignored) {
                // 범위를 벗어난 ID도 같은 오류로 응답한다.
            }
        }
        throw ApiException.badRequest("INVALID_ID", "ID는 양의 10진 문자열이어야 합니다.");
    }

    /** JSON 문자열 ID. 형식이 틀리면 null을 돌려준다. */
    public static Long parseIdOrNull(JsonNode value) {
        if (value == null || !value.isString() || !DECIMAL_ID.matcher(value.asString()).matches()) {
            return null;
        }
        try {
            long id = Long.parseLong(value.asString());
            return id > 0 ? id : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** 0 이상 안전 정수 금액이면 true. */
    public static boolean isAmount(JsonNode value, long minimum) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            return false;
        }
        long amount = value.asLong();
        return amount >= minimum && amount <= MAX_SAFE_INTEGER;
    }

    /** YYYY-MM-DD 문자열이면 날짜, 아니면 null. */
    public static LocalDate parseDateOrNull(JsonNode value) {
        if (value == null || !value.isString()) {
            return null;
        }
        return parseDateOrNull(value.asString());
    }

    public static LocalDate parseDateOrNull(String value) {
        if (value == null || !value.matches("^\\d{4}-\\d{2}-\\d{2}$")) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }

    public static String etag(long version) {
        return "\"" + version + "\"";
    }

    public static ProblemResponse.FieldErrorDetail fieldError(String field, String code, String message) {
        return new ProblemResponse.FieldErrorDetail(field, code, message);
    }

    public static void throwIfInvalid(List<ProblemResponse.FieldErrorDetail> errors) {
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    public static void requirePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.badRequest("INVALID_PAGE", "페이지와 페이지 크기를 확인해 주세요.");
        }
    }
}
