package com.ssafy.planner.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** 여행 함께 쓰기(결정 D48)는 기본 켜짐이고 설정으로 끌 수 있다. */
class TripSharingPropertiesTest {
    @Test
    void onByDefaultAndCanBeTurnedOff() {
        assertTrue(bind(Map.of()).enabled());
        assertFalse(bind(Map.of("ssafy.trip-sharing.enabled", "false")).enabled());
    }

    private static TripSharingProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("ssafy.trip-sharing", TripSharingProperties.class);
    }
}
