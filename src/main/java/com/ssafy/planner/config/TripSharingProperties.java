package com.ssafy.planner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 여행 함께 쓰기(결정 D48). 기본은 켜짐이고 {@code TRIP_SHARING_ENABLED=false}로 끈다.
 * 꺼져 있어도 이미 있던 멤버와 초대는 그대로 쓰고 정리할 수 있다. 새로 함께하는 요청(아이디 확인, 초대, 링크, 수락)만 막는다.
 */
@ConfigurationProperties(prefix = "ssafy.trip-sharing")
public record TripSharingProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("8") int maxMembers,
        @DefaultValue("7") int invitationValidDays) {

    public TripSharingProperties {
        if (maxMembers < 2 || invitationValidDays < 1) {
            throw new IllegalStateException("ssafy.trip-sharing limits must be positive.");
        }
    }
}
