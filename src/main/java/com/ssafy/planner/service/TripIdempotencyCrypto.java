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

@Component
public class TripIdempotencyCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] digestKey;
    private final byte[] encryptionKey;

    public TripIdempotencyCrypto(
            @Value("${ssafy.idempotency.master-key:${ssafy.jwt.secret-string}}") String masterKey) {
        byte[] source = masterKey.getBytes(StandardCharsets.UTF_8);
        if (source.length < 32) {
            throw new IllegalStateException("Idempotency master key must be at least 32 bytes.");
        }
        digestKey = deriveKey(source, "trip-budget-planner/idempotency/digest/v1");
        encryptionKey = deriveKey(source, "trip-budget-planner/idempotency/encryption/v1");
        Arrays.fill(source, (byte) 0);
    }

    public byte[] digest(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(digestKey, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable.", exception);
        }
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
            throw new IllegalStateException("Idempotency response encryption failed.", exception);
        }
    }

    public byte[] decrypt(byte[] encrypted) {
        if (encrypted == null || encrypted.length <= 12) {
            throw new IllegalStateException("Stored idempotency response is invalid.");
        }
        try {
            byte[] nonce = Arrays.copyOfRange(encrypted, 0, 12);
            byte[] ciphertext = Arrays.copyOfRange(encrypted, 12, encrypted.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encryptionKey, "AES"), new GCMParameterSpec(128, nonce));
            return cipher.doFinal(ciphertext);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Stored idempotency response could not be decrypted.", exception);
        }
    }

    private static byte[] deriveKey(byte[] source, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(source, "HmacSHA256"));
            return mac.doFinal(purpose.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable.", exception);
        }
    }
}
