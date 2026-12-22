package com.ssafy.planner.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 아이디 확인과 앱 초대 요청. 아이디는 정확히 일치만 찾는다(로그인과 같은 비교 규칙). */
public record InviteeLoginIdRequest(@NotBlank @Size(max = 100) String loginId) {
}
