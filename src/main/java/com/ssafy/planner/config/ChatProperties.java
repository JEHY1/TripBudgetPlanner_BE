package com.ssafy.planner.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** 여행 도우미 챗봇 설정(결정 D42). 키는 환경변수로만 받는다. */
@Validated
@ConfigurationProperties(prefix = "ssafy.chat")
public record ChatProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("30") @Min(0) int dailyLimitPerUser,
        @DefaultValue("300") @Min(0) int dailyLimitTotal,
        @DefaultValue("4") @Min(1) @Max(20) int maxConcurrent,
        /* 동시 처리 자리가 날 때까지 기다리는 시간. 넘으면 503 CHAT_BUSY. */
        @DefaultValue("PT2S") @NotNull Duration concurrencyWait,
        /* 질문 하나의 전체 제한 시간. AI, 날씨, 관광정보 호출을 모두 포함한다. */
        @DefaultValue("PT45S") @NotNull Duration totalTimeout,
        @DefaultValue("4") @Min(0) int maxToolRounds,
        @DefaultValue("8") @Min(0) int maxToolCalls,
        @DefaultValue("30") @Min(1) int retentionDays,
        @DefaultValue @NotNull Ai ai) {

    public record Ai(
            @DefaultValue("") String apiKey,
            @DefaultValue("") String baseUrl,
            @DefaultValue("") String model,
            /* AI 호출 한 번의 제한 시간. */
            @DefaultValue("PT30S") @NotNull Duration callTimeout,
            @DefaultValue("4000") @Min(1) int maxCompletionTokens,
            /* 비우면 none. 이 값을 받지 않는 모델이면 omit(보내지 않음). */
            @DefaultValue("none") String reasoningEffort) {
        private static final String OMIT_REASONING_EFFORT = "omit";

        public Ai {
            // compose가 빈 환경변수를 넘겨도 기본값을 쓴다.
            reasoningEffort = reasoningEffort == null || reasoningEffort.isBlank() ? "none" : reasoningEffort.strip();
        }

        public boolean sendsReasoningEffort() {
            return !OMIT_REASONING_EFFORT.equalsIgnoreCase(reasoningEffort);
        }

        public boolean configured() {
            return !apiKey.isBlank() && !baseUrl.isBlank() && !model.isBlank();
        }

        /** 로그에 키가 나가지 않게 한다. */
        @Override
        public String toString() {
            return "Ai[model=" + model + "]";
        }
    }

    /** 처리 중 표시가 남아 있어도 이 시간이 지나면 중단된 것으로 본다(서버 재시작 등). */
    public Duration staleAfter() {
        return totalTimeout.plusSeconds(30);
    }
}
