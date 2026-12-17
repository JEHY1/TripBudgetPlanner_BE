package com.ssafy.planner.external;

import com.ssafy.planner.config.WebPushProperties;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 표준 Web Push(RFC 8030) + 메시지 암호화(RFC 8291) + VAPID(RFC 8292). JDK HttpClient로 직접 보낸다. */
public class VapidWebPushSender implements WebPushSender {
    private static final Logger LOGGER = LoggerFactory.getLogger(VapidWebPushSender.class);
    /** VAPID JWT 유효 시간. RFC 8292는 24시간 이하를 요구한다. */
    private static final Duration JWT_LIFETIME = Duration.ofHours(12);

    private final HttpClient httpClient;
    private final WebPushProperties properties;
    private final Clock clock;
    private final String publicKey;
    private final ECPrivateKey privateKey;

    public VapidWebPushSender(HttpClient httpClient, WebPushProperties properties, Clock clock) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.clock = clock;
        String loadedPublic = null;
        ECPrivateKey loadedPrivate = null;
        if (!properties.enabled()) {
            LOGGER.warn("Web Push is disabled (WEB_PUSH_ENABLED=false); push delivery is skipped.");
        } else if (!properties.hasVapidKeys()) {
            LOGGER.warn("Web Push VAPID keys or subject are not configured "
                    + "(WEB_PUSH_VAPID_PUBLIC_KEY / WEB_PUSH_VAPID_PRIVATE_KEY / WEB_PUSH_VAPID_SUBJECT); "
                    + "push delivery is skipped.");
        } else {
            try {
                byte[] publicBytes = WebPushCrypto.decodeBase64Url(properties.vapidPublicKey());
                ECPublicKey parsedPublic = WebPushCrypto.publicKey(publicBytes);
                ECPrivateKey parsedPrivate = WebPushCrypto.privateKey(
                        WebPushCrypto.decodeBase64Url(properties.vapidPrivateKey()));
                byte[] probe = "vapid-key-pair-check".getBytes(StandardCharsets.US_ASCII);
                if (!WebPushCrypto.verify(parsedPublic, probe, WebPushCrypto.sign(parsedPrivate, probe))) {
                    throw new GeneralSecurityException("VAPID public and private keys do not match.");
                }
                loadedPublic = WebPushCrypto.encodeBase64Url(publicBytes);
                loadedPrivate = parsedPrivate;
            } catch (GeneralSecurityException | IllegalArgumentException exception) {
                LOGGER.warn("Web Push VAPID keys are invalid ({}); push delivery is skipped.", exception.getMessage());
            }
        }
        this.publicKey = loadedPublic;
        this.privateKey = loadedPrivate;
    }

    @Override
    public boolean isReady() {
        return privateKey != null;
    }

    @Override
    public String publicKey() {
        return publicKey;
    }

    @Override
    public Result send(Target target, byte[] payload, Duration ttl) {
        if (!isReady()) {
            throw new IllegalStateException("Web Push sender is not configured.");
        }
        URI endpoint = URI.create(target.endpoint());
        byte[] body;
        String jwt;
        try {
            body = WebPushCrypto.encrypt(payload, target.p256dh(), target.auth());
            jwt = WebPushCrypto.vapidJwt(audience(endpoint), properties.vapidSubject(),
                    clock.instant().plus(JWT_LIFETIME), privateKey);
        } catch (GeneralSecurityException exception) {
            throw new DeliveryException("ENCRYPTION_FAILED", false, exception);
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(properties.requestTimeout())
                .header("TTL", Long.toString(Math.max(0, ttl.toSeconds())))
                .header("Urgency", "normal")
                .header("Content-Type", "application/octet-stream")
                .header("Content-Encoding", "aes128gcm")
                .header("Authorization", "vapid t=" + jwt + ", k=" + publicKey)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return new Result(
                    response.statusCode(),
                    response.headers().firstValue("Retry-After").flatMap(this::parseRetryAfter).orElse(null),
                    response.headers().firstValue("Location").map(VapidWebPushSender::messageId).orElse(null));
        } catch (HttpTimeoutException exception) {
            throw new DeliveryException("TIMEOUT", true, exception);
        } catch (IOException exception) {
            throw new DeliveryException("NETWORK_ERROR", true, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("INTERRUPTED", true, exception);
        }
    }

    /** VAPID {@code aud}: endpoint의 origin. */
    static String audience(URI endpoint) {
        return endpoint.getScheme() + "://" + endpoint.getHost() + (endpoint.getPort() == -1 ? "" : ":" + endpoint.getPort());
    }

    private Optional<Duration> parseRetryAfter(String value) {
        String trimmed = value.trim();
        try {
            return Optional.of(Duration.ofSeconds(Math.max(0, Long.parseLong(trimmed))));
        } catch (NumberFormatException notSeconds) {
            try {
                ZonedDateTime at = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
                Duration wait = Duration.between(clock.instant(), at.toInstant());
                return Optional.of(wait.isNegative() ? Duration.ZERO : wait);
            } catch (DateTimeParseException notDate) {
                return Optional.empty();
            }
        }
    }

    private static String messageId(String location) {
        String path = location.replaceAll("[?#].*$", "");
        String last = path.substring(path.lastIndexOf('/') + 1);
        if (last.isBlank()) {
            return null;
        }
        return last.length() > 255 ? last.substring(0, 255) : last;
    }
}
