package com.ssafy.planner.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 기상청 단기예보와 중기예보 조회 설정. 키가 비어 있으면 날씨 없이 답한다. */
@ConfigurationProperties(prefix = "ssafy.kma")
public record KmaProperties(
        @DefaultValue("") String serviceKey,
        @DefaultValue("https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0") String shortTermBaseUrl,
        @DefaultValue("https://apis.data.go.kr/1360000/MidFcstInfoService") String midTermBaseUrl,
        @DefaultValue("PT3S") Duration connectTimeout,
        @DefaultValue("PT6S") Duration readTimeout) {

    public boolean hasServiceKey() {
        return !serviceKey.isBlank();
    }

    /** 로그에 키가 나가지 않게 한다. */
    @Override
    public String toString() {
        return "KmaProperties[]";
    }
}
