package com.ssafy.planner.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 한국문화정보원 한눈에보는문화정보 공연 수집 설정(결정 D46). 키가 없거나 꺼져 있어도 서버는 기동한다. */
@ConfigurationProperties(prefix = "ssafy.performance")
public record PerformanceProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String serviceKey,
        @DefaultValue("https://apis.data.go.kr/B553457/cultureinfo") String baseUrl,
        @DefaultValue("PT3S") Duration connectTimeout,
        @DefaultValue("PT5S") Duration callTimeout,
        @DefaultValue("PT0.25S") Duration callGap,
        @DefaultValue("PT1S") Duration rateLimitBackoff,
        @DefaultValue("93") int collectDays,
        @DefaultValue("500") int listPageSize,
        @DefaultValue("100") int maxListCallsPerDay,
        @DefaultValue("3000") int maxDetailSyncCallsPerDay,
        @DefaultValue("800") int maxDetailViewCallsPerDay) {

    public PerformanceProperties {
        if (collectDays < 1 || listPageSize < 1 || maxListCallsPerDay < 1 || maxDetailSyncCallsPerDay < 1
                || maxDetailViewCallsPerDay < 1) {
            throw new IllegalStateException("ssafy.performance limits must be positive.");
        }
    }

    public boolean hasServiceKey() {
        return !serviceKey.isBlank();
    }

    /** 로그에 키가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "PerformanceProperties[enabled=" + enabled + "]";
    }
}
