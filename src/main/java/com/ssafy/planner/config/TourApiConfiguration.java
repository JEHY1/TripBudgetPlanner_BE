package com.ssafy.planner.config;

import com.ssafy.planner.external.HttpTourApiClient;
import com.ssafy.planner.external.TourApiClient;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(TourApiProperties.class)
public class TourApiConfiguration {
    @Bean
    TourApiClient tourApiClient(TourApiProperties properties, ObjectMapper objectMapper) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return new HttpTourApiClient(httpClient, properties, objectMapper);
    }
}
