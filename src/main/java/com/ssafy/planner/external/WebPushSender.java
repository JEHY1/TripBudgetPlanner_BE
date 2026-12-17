package com.ssafy.planner.external;

import java.time.Duration;

/**
 * 브라우저 벤더 푸시 서비스로 Web Push 메시지 한 건을 보낸다.
 * 구현을 바꿔도(FCM HTTP v1 등) 발송 워커는 그대로 쓸 수 있게 HTTP 결과만 돌려준다.
 */
public interface WebPushSender {
    /** VAPID 키가 설정돼 있고 올바르면 true. false면 발송을 건너뛴다. */
    boolean isReady();

    /** 브라우저 {@code applicationServerKey}로 쓸 VAPID 공개키(base64url). 준비되지 않았으면 null. */
    String publicKey();

    /**
     * 페이로드를 암호화해 보낸다. HTTP 응답을 받으면 상태와 관계없이 결과를 돌려준다.
     *
     * @throws DeliveryException 응답을 받지 못했거나(네트워크·시간 초과) 구독 키로 암호화할 수 없을 때
     */
    Result send(Target target, byte[] payload, Duration ttl);

    /** 구독 endpoint와 브라우저 키(p256dh 65바이트, auth 16바이트). 로그에 남기지 않는다. */
    record Target(String endpoint, byte[] p256dh, byte[] auth) {
        @Override
        public String toString() {
            return "Target[redacted]";
        }
    }

    /**
     * @param statusCode 푸시 서비스 HTTP 상태
     * @param retryAfter 응답의 Retry-After(없으면 null)
     * @param messageId 성공 응답 Location의 마지막 경로(없으면 null)
     */
    record Result(int statusCode, Duration retryAfter, String messageId) {
    }

    /** 응답 없이 끝난 시도. {@code retryable}이면 일시 오류로 다시 시도한다. */
    class DeliveryException extends RuntimeException {
        private final String code;
        private final boolean retryable;

        public DeliveryException(String code, boolean retryable, Throwable cause) {
            super(code, cause);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() {
            return code;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
