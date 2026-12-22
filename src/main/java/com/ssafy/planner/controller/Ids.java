package com.ssafy.planner.controller;

import com.ssafy.planner.exception.ApiException;

/** 경로의 ID. {@link TripController}와 같은 규칙이다. */
final class Ids {
    private Ids() {
    }

    static long parse(String value) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // 형식이 틀린 값과 범위를 벗어난 값은 같은 오류로 답한다.
        }
        throw ApiException.badRequest("INVALID_ID", "ID는 양의 10진 문자열이어야 합니다.");
    }
}
