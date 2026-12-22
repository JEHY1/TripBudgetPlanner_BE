package com.ssafy.planner.model;

import java.time.Instant;

public record UserResponse(String id, String loginId, String nickname, boolean tutorialCompleted) {
}
