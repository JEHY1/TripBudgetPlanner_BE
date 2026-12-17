package com.ssafy.planner.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 영수증 OCR 공급자 설정. 키·엔드포인트는 환경변수로만 받는다(.env.example 참고).
 * `provider`가 local(기본)이면 외부 호출을 하지 않는다.
 */
@ConfigurationProperties(prefix = "ssafy.receipt.ocr")
public class ReceiptOcrProperties {
    /** local | clova | azure */
    private String provider = "local";
    /** 공급자 호출 한 건(Azure는 제출+결과 조회 전체)의 최대 시간. 넘으면 OCR_TIMEOUT. */
    private Duration timeout = Duration.ofSeconds(15);
    private Duration connectTimeout = Duration.ofSeconds(5);
    private final Clova clova = new Clova();
    private final Azure azure = new Azure();

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Clova getClova() {
        return clova;
    }

    public Azure getAzure() {
        return azure;
    }

    /** NAVER CLOVA OCR Document(영수증) 도메인의 API Gateway 연동 값. */
    public static class Clova {
        /** 예: https://xxxx.apigw.ntruss.com/custom/v1/{domainId}/{invokeKey}/document/receipt */
        private String invokeUrl = "";
        /** X-OCR-SECRET 헤더 값. */
        private String secret = "";
        /** 공급자 권장 처리량(계정당 1 TPS)에 맞춘 호출 간 최소 간격. */
        private Duration minInterval = Duration.ofSeconds(1);

        public boolean isConfigured() {
            return invokeUrl != null && !invokeUrl.isBlank() && secret != null && !secret.isBlank();
        }

        public String getInvokeUrl() {
            return invokeUrl;
        }

        public void setInvokeUrl(String invokeUrl) {
            this.invokeUrl = invokeUrl;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public Duration getMinInterval() {
            return minInterval;
        }

        public void setMinInterval(Duration minInterval) {
            this.minInterval = minInterval;
        }
    }

    /** Azure AI Document Intelligence `prebuilt-receipt`(Korea Central 리소스 권장). */
    public static class Azure {
        /** 예: https://<resource>.cognitiveservices.azure.com */
        private String endpoint = "";
        /** Ocp-Apim-Subscription-Key 헤더 값. */
        private String key = "";
        private String apiVersion = "2024-11-30";
        private String modelId = "prebuilt-receipt";
        /** 비워 두면 공급자가 자동 감지한다. */
        private String locale = "ko-KR";
        /** Retry-After가 없을 때 결과 조회 간격. */
        private Duration pollInterval = Duration.ofSeconds(1);

        public boolean isConfigured() {
            return endpoint != null && !endpoint.isBlank() && key != null && !key.isBlank();
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public String getApiVersion() {
            return apiVersion;
        }

        public void setApiVersion(String apiVersion) {
            this.apiVersion = apiVersion;
        }

        public String getModelId() {
            return modelId;
        }

        public void setModelId(String modelId) {
            this.modelId = modelId;
        }

        public String getLocale() {
            return locale;
        }

        public void setLocale(String locale) {
            this.locale = locale;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }
    }
}
