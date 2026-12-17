package com.ssafy.planner.service;

import com.ssafy.planner.config.WebPushProperties;
import com.ssafy.planner.dto.PushSubscriptionRequest;
import com.ssafy.planner.dto.PushSubscriptionResponse;
import com.ssafy.planner.dto.VapidPublicKeyResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.external.WebPushSender;
import com.ssafy.planner.model.PushSubscriptionRecord;
import com.ssafy.planner.repository.PushSubscriptionRepository;

import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 웹 푸시 구독 등록·해제. 같은 endpoint는 한 행이다(브라우저 프로필 하나 = 구독 하나).
 * 다른 사용자로 로그인해 같은 브라우저에서 다시 등록하면 그 구독은 새 사용자에게 옮겨진다.
 */
@Service
public class PushSubscriptionService {
    private final PushSubscriptionRepository repository;
    private final PushSubscriptionCrypto crypto;
    private final WebPushSender sender;
    private final WebPushProperties properties;
    private final Clock clock;

    PushSubscriptionService(
            PushSubscriptionRepository repository,
            PushSubscriptionCrypto crypto,
            WebPushSender sender,
            WebPushProperties properties,
            Clock clock) {
        this.repository = repository;
        this.crypto = crypto;
        this.sender = sender;
        this.properties = properties;
        this.clock = clock;
    }

    public VapidPublicKeyResponse vapidPublicKey() {
        if (!sender.isReady()) {
            throw ApiException.webPushUnavailable();
        }
        return new VapidPublicKeyResponse(sender.publicKey());
    }

    /** 새 구독이면 {@code created = true}(201), 같은 endpoint 재등록이면 false(200). */
    @Transactional
    public Registration register(long userId, PushSubscriptionRequest request) {
        Instant now = clock.instant();
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        String endpoint = request.endpoint().trim();
        validateEndpoint(endpoint, errors);
        byte[] p256dh = decodeKey("keys.p256dh", request.keys().p256dh(), 65, errors);
        byte[] auth = decodeKey("keys.auth", request.keys().auth(), 16, errors);
        if (p256dh != null && !isP256Point(p256dh)) {
            errors.add(RequestValues.fieldError("keys.p256dh", "INVALID_KEY", "P-256 공개키가 아닙니다."));
        }
        Instant expiresAt = request.expirationTime() == null ? null : Instant.ofEpochMilli(request.expirationTime());
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            errors.add(RequestValues.fieldError("expirationTime", "EXPIRED", "이미 만료된 구독입니다."));
        }
        RequestValues.throwIfInvalid(errors);

        byte[] hash = crypto.endpointHash(endpoint);
        byte[] p256dhEnc = crypto.encrypt(p256dh);
        byte[] authEnc = crypto.encrypt(auth);
        Optional<PushSubscriptionRecord> existing = repository.lockByEndpointHash(hash);
        if (existing.isEmpty()) {
            try {
                long id = repository.insert(userId, hash,
                        crypto.encrypt(endpoint.getBytes(StandardCharsets.UTF_8)), p256dhEnc, authEnc, expiresAt, now);
                return new Registration(new PushSubscriptionResponse(Long.toString(id), now, expiresAt), true);
            } catch (DuplicateKeyException concurrent) {
                existing = repository.lockByEndpointHash(hash);
                if (existing.isEmpty()) {
                    throw concurrent;
                }
            }
        }
        PushSubscriptionRecord row = existing.get();
        repository.refresh(row.id(), userId, p256dhEnc, authEnc, expiresAt, now);
        return new Registration(
                new PushSubscriptionResponse(Long.toString(row.id()), row.createdAt(), expiresAt), false);
    }

    /** 사용자 소유 구독을 지운다. 없거나 다른 사용자 구독이면 404. */
    @Transactional
    public void unregister(long userId, long subscriptionId) {
        if (repository.deleteOwned(userId, subscriptionId) == 0) {
            throw ApiException.notFound();
        }
    }

    private void validateEndpoint(String endpoint, List<ProblemResponse.FieldErrorDetail> errors) {
        URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException exception) {
            errors.add(RequestValues.fieldError("endpoint", "INVALID_URL", "endpoint URL 형식이 아닙니다."));
            return;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean schemeAllowed = "https".equals(scheme) || (properties.allowInsecureEndpoints() && "http".equals(scheme));
        if (!schemeAllowed || uri.getHost() == null || uri.getRawUserInfo() != null) {
            errors.add(RequestValues.fieldError("endpoint", "INVALID_URL", "https endpoint가 필요합니다."));
            return;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean allowed = properties.allowedEndpointHosts().stream()
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .filter(value -> !value.isEmpty())
                .anyMatch(value -> host.equals(value) || host.endsWith("." + value));
        if (!allowed) {
            errors.add(RequestValues.fieldError(
                    "endpoint", "UNSUPPORTED_PUSH_SERVICE", "지원하지 않는 푸시 서비스입니다."));
        }
    }

    private static byte[] decodeKey(
            String field, String value, int expectedLength, List<ProblemResponse.FieldErrorDetail> errors) {
        try {
            byte[] decoded = Base64.getUrlDecoder()
                    .decode(value.trim().replace('+', '-').replace('/', '_').replace("=", ""));
            if (decoded.length == expectedLength) {
                return decoded;
            }
        } catch (IllegalArgumentException ignored) {
            // 아래에서 같은 오류로 보고한다.
        }
        errors.add(RequestValues.fieldError(field, "INVALID_KEY", expectedLength + "바이트 base64url 키가 필요합니다."));
        return null;
    }

    /** 비압축 점이고 P-256 곡선(y^2 = x^3 + ax + b mod p) 위에 있어야 한다. */
    private static boolean isP256Point(byte[] point) {
        if (point[0] != 0x04) {
            return false;
        }
        ECParameterSpec spec;
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            spec = parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("P-256 is unavailable.", exception);
        }
        BigInteger p = ((ECFieldFp) spec.getCurve().getField()).getP();
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(point, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(point, 33, 65));
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
            return false;
        }
        BigInteger left = y.multiply(y).mod(p);
        BigInteger right = x.pow(3).add(spec.getCurve().getA().multiply(x)).add(spec.getCurve().getB()).mod(p);
        return left.equals(right);
    }

    public record Registration(PushSubscriptionResponse subscription, boolean created) {
    }
}
