package com.ssafy.planner.config;

import com.ssafy.planner.external.VapidWebPushSender;
import com.ssafy.planner.external.WebPushSender;

import java.net.http.HttpClient;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(WebPushProperties.class)
public class WebPushConfiguration {
    @Bean
    WebPushSender webPushSender(WebPushProperties properties, Clock clock) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new VapidWebPushSender(httpClient, properties, clock);
    }
}
