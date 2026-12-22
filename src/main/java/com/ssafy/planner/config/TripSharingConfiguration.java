package com.ssafy.planner.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(TripSharingProperties.class)
public class TripSharingConfiguration {
}
