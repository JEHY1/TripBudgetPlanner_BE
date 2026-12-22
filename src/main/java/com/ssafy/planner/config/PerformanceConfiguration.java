package com.ssafy.planner.config;

import com.ssafy.planner.external.HttpPerformanceApiClient;
import com.ssafy.planner.external.PerformanceApiClient;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(PerformanceProperties.class)
public class PerformanceConfiguration {
    @Bean
    PerformanceApiClient performanceApiClient(PerformanceProperties properties) {
        // 키가 든 주소를 다른 곳으로 다시 보내지 않도록 리다이렉트를 따라가지 않는다
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new HttpPerformanceApiClient(httpClient, properties);
    }
}
