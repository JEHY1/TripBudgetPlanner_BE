package com.ssafy.planner.external;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 공급자 응답을 {@link ReceiptOcrClient.OcrResult}로 정규화할 때 쓰는 공통 변환. 실패하면 null을 돌려준다. */
final class OcrValues {
    private OcrValues() {
    }

    /** "12,500원", "-1,000", "14.50" 같은 문자열에서 금액을 읽는다. 숫자가 없으면 null. */
    static BigDecimal decimal(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder digits = new StringBuilder();
        boolean negative = false;
        boolean dot = false;
        for (char c : raw.strip().toCharArray()) {
            if (Character.isDigit(c)) {
                digits.append(c);
            } else if (c == '.' && !dot && !digits.isEmpty()) {
                digits.append(c);
                dot = true;
            } else if (c == '-' && digits.isEmpty()) {
                negative = true;
            }
        }
        if (digits.isEmpty() || ".".contentEquals(digits)) {
            return null;
        }
        if (digits.charAt(digits.length() - 1) == '.') {
            digits.setLength(digits.length() - 1);
        }
        BigDecimal value = new BigDecimal(digits.toString());
        return negative ? value.negate() : value;
    }

    static Long amount(String raw) {
        return amount(decimal(raw));
    }

    /** 계약의 금액은 정수다. 소수 금액(외화)은 반올림한다. */
    static Long amount(BigDecimal value) {
        if (value == null) {
            return null;
        }
        try {
            return value.setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException exception) {
            return null;
        }
    }

    static LocalDate date(String year, String month, String day) {
        try {
            int y = Integer.parseInt(year.strip());
            if (y < 100) {
                y += 2000;
            }
            return LocalDate.of(y, Integer.parseInt(month.strip()), Integer.parseInt(day.strip()));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** yyyy-MM-dd */
    static LocalDate isoDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.strip());
        } catch (DateTimeException exception) {
            return null;
        }
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    static String currency(String raw) {
        String value = trimToNull(raw);
        if (value == null || value.length() != 3) {
            return null;
        }
        return value.toUpperCase(Locale.ROOT);
    }

    /** 노드가 문자열이면 그 값, 아니면 null. */
    static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        return value.isValueNode() ? trimToNull(value.asString()) : null;
    }

    /** 0~1 숫자만 신뢰도로 넣는다. */
    static void putConfidence(Map<String, Double> target, String field, JsonNode value) {
        if (value != null && value.isNumber()) {
            double confidence = value.asDouble();
            if (confidence >= 0 && confidence <= 1) {
                target.put(field, confidence);
            }
        }
    }

    static String imageFormat(String mimeType) {
        if (mimeType == null) {
            return null;
        }
        return switch (mimeType.toLowerCase(Locale.ROOT)) {
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/png" -> "png";
            default -> null;
        };
    }
}
