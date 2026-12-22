package com.ssafy.planner.model;

import java.time.Instant;

public record UserAccount(long id, String loginId, String passwordHash, String nickname,
        boolean tutorialCompleted) {
    public UserResponse response() {
        return new UserResponse(Long.toString(id), loginId, nickname, tutorialCompleted);
    }

    @Override
    public String toString() {
        return "UserAccount[id=" + id + ", loginId=" + loginId + ", passwordHash=[REDACTED], nickname="
                + nickname + ", tutorialCompleted=" + tutorialCompleted + "]";
    }
}
