package com.ssafy.planner.security;

import java.util.UUID;

/** 인증된 사용자와 로그인 세션. `sessionId`는 `refresh_sessions.family_id`이며 refresh 회전 뒤에도 같다. */
public record AuthPrincipal(long userId, UUID sessionId) {
}
