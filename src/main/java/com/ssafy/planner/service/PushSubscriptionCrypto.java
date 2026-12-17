package com.ssafy.planner.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 푸시 구독 endpoint·키 보호 저장(계약 6.3, 데이터 모델 3.5).
 * endpoint는 HMAC-SHA256 해시로 찾고, endpoint와 키 원문은 AES-256-GCM으로 암호화한다.
 * 마스터 키를 바꾸면 저장된 구독을 읽을 수 없으므로 고정해 둔다.
 */
@Component
public class PushSubscriptionCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] digestKey;
    private final byte[] encryptionKey;

    public PushSubscriptionCrypto(@Value("${ssafy.web-push.subscription-key}") String masterKey) {
        byte[] source = masterKey.getBytes(StandardCharsets.UTF_8);
        if (source.length < 32) {
            throw new IllegalStateException("Push subscription key must be at least 32 bytes.");
        }
        digestKey = hmac(source, "trip-budget-planner/push-subscription/digest/v1".getBytes(StandardCharsets.UTF_8));
        encryptionKey = hmac(source, "trip-budget-planner/push-subscription/encryption/v1"
                .getBytes(StandardCharsets.UTF_8));
        Arrays.fill(source, (byte) 0);
    }

    public byte[] endpointHash(String endpoint) {
        return hmac(digestKey, endpoint.getBytes(StandardCharsets.UTF_8));
    }

    public byte[] encrypt(byte[] plaintext) {
        try {
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encryptionKey, "AES"), new GCMParameterSpec(128, nonce));
            byte[] ciphertext = cipher.doFinal(plaintext);
            byte[] result = Arrays.copyOf(nonce, nonce.length + ciphertext.length);
            System.arraycopy(ciphertext, 0, result, nonce.length, ciphertext.length);
            return result;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Push subscription encryption failed.", exception);
        }
    }

    public byte[] decrypt(byte[] encrypted) {
        if (encrypted == null || encrypted.length <= 12) {
            throw new IllegalStateException("Stored push subscription is invalid.");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encryptionKey, "AES"),
                    new GCMParameterSpec(128, encrypted, 0, 12));
            return cipher.doFinal(encrypted, 12, encrypted.length - 12);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Stored push subscription could not be decrypted.", exception);
        }
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable.", exception);
        }
    }
}
