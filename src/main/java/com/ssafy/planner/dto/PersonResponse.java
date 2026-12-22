package com.ssafy.planner.dto;

/**
 * 여행 안에서 보이는 사람(결정 D48). 같은 여행 멤버에게만 나간다.
 * {@code state}가 {@code WITHDRAWN}(회원 탈퇴)이나 {@code UNKNOWN}(기능 전 기록)이면 나머지는 null이다.
 */
public record PersonResponse(State state, String userId, String nickname, String loginIdMasked) {
    public enum State {
        USER,
        WITHDRAWN,
        UNKNOWN
    }

    public static final PersonResponse WITHDRAWN_USER = new PersonResponse(State.WITHDRAWN, null, null, null);
    public static final PersonResponse UNKNOWN_USER = new PersonResponse(State.UNKNOWN, null, null, null);

    public static PersonResponse user(long userId, String nickname, String loginId) {
        return new PersonResponse(State.USER, Long.toString(userId), nickname, mask(loginId));
    }

    /** 기록한 사람. tracked가 false면 기능 전 기록, 사람이 null이면 탈퇴한 사람이다. */
    public static PersonResponse recorder(boolean tracked, Long userId, String nickname, String loginId) {
        if (!tracked) {
            return UNKNOWN_USER;
        }
        return userId == null || loginId == null ? WITHDRAWN_USER : user(userId, nickname, loginId);
    }

    /** 앞 두 글자 + {@code ***}. 두 글자 이하면 첫 글자 + {@code ***}. 같은 닉네임을 구분하는 용도다. */
    public static String mask(String loginId) {
        if (loginId == null || loginId.isEmpty()) {
            return null;
        }
        int length = loginId.codePointCount(0, loginId.length());
        int keep = length <= 2 ? 1 : 2;
        return loginId.substring(0, loginId.offsetByCodePoints(0, keep)) + "***";
    }
}
