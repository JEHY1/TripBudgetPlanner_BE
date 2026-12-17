package com.ssafy.planner.trip;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class TripConfiguration {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    @Bean
    Clock tripClock() {
        return Clock.system(BUSINESS_ZONE);
    }
}
