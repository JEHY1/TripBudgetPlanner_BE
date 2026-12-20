package com.ssafy.planner.config;

import com.ssafy.planner.external.ChatAiClient;
import com.ssafy.planner.external.KmaForecastClient;
import com.ssafy.planner.external.OpenAiChatAiClient;

import java.net.http.HttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/** AI 키나 기상청 키가 없어도 빈은 만들어지고 서버는 기동한다. 챗봇 또는 날씨만 꺼진다. */
@Configuration
@EnableConfigurationProperties({ChatProperties.class, KmaProperties.class})
public class ChatConfiguration {
    @Bean
    ChatAiClient chatAiClient(ChatProperties properties) {
        return new OpenAiChatAiClient(properties.ai());
    }

    @Bean
    KmaForecastClient kmaForecastClient(KmaProperties properties, ObjectMapper objectMapper) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return new KmaForecastClient(httpClient, properties, objectMapper);
    }
}
