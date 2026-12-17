package com.ssafy.planner.config;

import com.ssafy.planner.external.AzureReceiptOcrClient;
import com.ssafy.planner.external.ClovaReceiptOcrClient;
import com.ssafy.planner.external.LocalReceiptOcrClient;
import com.ssafy.planner.external.ReceiptOcrClient;

import java.net.http.HttpClient;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * `ssafy.receipt.ocr.provider`(RECEIPT_OCR_PROVIDER)로 OCR 구현을 고른다. 기본은 외부 호출이 없는 local.
 * clova/azure를 골랐는데 키가 없으면 기동을 멈춘다(조용히 local로 바뀌지 않게).
 */
@Configuration
@EnableConfigurationProperties(ReceiptOcrProperties.class)
public class ReceiptOcrConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReceiptOcrConfiguration.class);

    @Bean
    ReceiptOcrClient receiptOcrClient(ReceiptOcrProperties properties, ObjectMapper objectMapper) {
        ReceiptOcrClient client = createClient(properties.getProvider(), properties, objectMapper);
        LOGGER.info("Receipt OCR provider: {}", client.providerName());
        return client;
    }

    /** 공급자 이름으로 구현을 만든다. PoC 실행 도구도 같은 경로를 쓴다. */
    public static ReceiptOcrClient createClient(String provider, ReceiptOcrProperties properties, ObjectMapper objectMapper) {
        String normalized = provider == null || provider.isBlank() ? "local" : provider.strip().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "local" -> new LocalReceiptOcrClient();
            case "clova" -> new ClovaReceiptOcrClient(httpClient(properties), properties, objectMapper);
            case "azure" -> new AzureReceiptOcrClient(httpClient(properties), properties, objectMapper);
            default -> throw new IllegalStateException("Unknown receipt OCR provider: " + normalized + " (local|clova|azure)");
        };
    }

    private static HttpClient httpClient(ReceiptOcrProperties properties) {
        return HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }
}
