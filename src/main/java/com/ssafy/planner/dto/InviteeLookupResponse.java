package com.ssafy.planner.dto;

/** 아이디 확인 결과. 닉네임만 준다(사용자 ID, 가입일 등은 주지 않는다). */
public record InviteeLookupResponse(String loginId, String nickname, Status status) {
    public enum Status {
        INVITABLE,
        ALREADY_MEMBER,
        ALREADY_INVITED,
        SELF
    }
}
