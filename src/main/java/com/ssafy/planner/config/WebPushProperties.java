package com.ssafy.planner.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 표준 Web Push(VAPID) 발송 설정. VAPID 키는 환경변수로만 받는다(커밋 금지).
 * 공개키·개인키·subject 중 하나라도 비어 있으면 발송을 건너뛰고 기동 시 경고만 남긴다.
 *
 * @param enabled 발송 스위치(WEB_PUSH_ENABLED). false면 구독 API는 동작하고 발송만 하지 않는다
 * @param vapidPublicKey 비압축 P-256 공개키(65바이트) base64url
 * @param vapidPrivateKey P-256 개인 스칼라(32바이트) base64url
 * @param vapidSubject {@code mailto:} 연락처 또는 https URL
 * @param ttl 푸시 서비스 보관 시간. 이 시간이 지난 알림은 재시도하지 않는다
 * @param backoff 재시도 간격. n번째 실패 뒤 n번째 값(최초 전송 포함 시도 수 = 이 목록 길이 + 1)
 * @param claimLease 한 시도가 발송 중일 때 다른 워커가 같은 delivery를 잡지 못하게 하는 시간
 * @param allowedEndpointHosts 구독 endpoint 호스트 허용 목록(그 호스트 또는 하위 도메인)
 * @param allowInsecureEndpoints http endpoint 허용(테스트 목 서버 전용)
 * @param subscriptionKey 구독 endpoint·키 암호화 마스터 키(PUSH_SUBSCRIPTION_ENC_KEY, 32바이트 이상)
 */
@ConfigurationProperties(prefix = "ssafy.web-push")
public record WebPushProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("") String vapidPublicKey,
        @DefaultValue("") String vapidPrivateKey,
        @DefaultValue("") String vapidSubject,
        @DefaultValue("PT12H") Duration ttl,
        @DefaultValue({"PT1M", "PT5M", "PT15M", "PT1H"}) List<Duration> backoff,
        @DefaultValue("PT2M") Duration claimLease,
        @DefaultValue("PT5S") Duration connectTimeout,
        @DefaultValue("PT10S") Duration requestTimeout,
        @DefaultValue("100") int batchSize,
        @DefaultValue({"fcm.googleapis.com", "push.services.mozilla.com", "push.apple.com", "notify.windows.com"})
        List<String> allowedEndpointHosts,
        @DefaultValue("false") boolean allowInsecureEndpoints,
        @DefaultValue("") String subscriptionKey) {

    public boolean hasVapidKeys() {
        return !vapidPublicKey.isBlank() && !vapidPrivateKey.isBlank() && !vapidSubject.isBlank();
    }

    /** 최초 전송을 포함한 최대 시도 수. */
    public int maxAttempts() {
        return backoff.size() + 1;
    }
}
