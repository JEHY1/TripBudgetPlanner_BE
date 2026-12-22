package com.ssafy.planner.config;

import com.ssafy.planner.model.TransportMode;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 국토교통부 TAGO 운임 조회 설정(결정 D44). 키가 없거나 꺼져 있어도 서버는 기동한다. */
@ConfigurationProperties(prefix = "ssafy.transport")
public record TransportProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String serviceKey,
        @DefaultValue("https://apis.data.go.kr/1613000") String baseUrl,
        @DefaultValue("PT3S") Duration connectTimeout,
        @DefaultValue("PT5S") Duration callTimeout,
        @DefaultValue("PT8S") Duration lookupTimeout,
        @DefaultValue("PT1S") Duration rateLimitBackoff,
        @DefaultValue("2") int busSearchableDays,
        @DefaultValue("44") int trainSearchableDays,
        @DefaultValue("3000") int maxCallsPerDay,
        @DefaultValue("420") int maxCallsPerUserPerDay,
        @DefaultValue("60") int maxRequestsPerUserPerMinute,
        @DefaultValue("15") int maxCallsPerSecond,
        @DefaultValue("6") int maxConcurrentCalls) {

    public TransportProperties {
        if (busSearchableDays < 0 || trainSearchableDays < 0 || maxCallsPerDay < 1 || maxCallsPerUserPerDay < 1
                || maxRequestsPerUserPerMinute < 1 || maxCallsPerSecond < 1 || maxConcurrentCalls < 1) {
            throw new IllegalStateException("ssafy.transport limits must be positive.");
        }
    }

    public boolean hasServiceKey() {
        return !serviceKey.isBlank();
    }

    /** 오늘부터 이 날수까지는 그 날짜의 운임을 조회한다. 그 뒤는 참고 운임이다. */
    public int searchableDays(TransportMode mode) {
        return mode == TransportMode.TRAIN ? trainSearchableDays : busSearchableDays;
    }

    /** 로그에 키가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "TransportProperties[enabled=" + enabled + "]";
    }
}
