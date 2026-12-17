package com.ssafy.planner.external;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.interfaces.ECPrivateKey;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** 브라우저(user agent) 쪽 RFC 8291 복호화. 목 푸시 서비스와 테스트에서만 쓴다. */
public final class WebPushTestDecryptor {
    private WebPushTestDecryptor() {
    }

    public static byte[] decrypt(byte[] body, ECPrivateKey userAgentPrivate, byte[] userAgentPublic, byte[] authSecret)
            throws GeneralSecurityException {
        ByteBuffer buffer = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        buffer.get(salt);
        int recordSize = buffer.getInt();
        int idLength = buffer.get() & 0xff;
        byte[] serverPublic = new byte[idLength];
        buffer.get(serverPublic);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);
        if (ciphertext.length > recordSize) {
            throw new GeneralSecurityException("Only single-record messages are expected.");
        }
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(userAgentPrivate);
        agreement.doPhase(WebPushCrypto.publicKey(serverPublic), true);
        byte[] keyInfo = WebPushCrypto.concat("WebPush: info".getBytes(StandardCharsets.US_ASCII), new byte[] {0},
                userAgentPublic, serverPublic);
        byte[] ikm = WebPushCrypto.hkdf(authSecret, agreement.generateSecret(), keyInfo, 32);
        byte[] cek = WebPushCrypto.hkdf(salt, ikm, label("Content-Encoding: aes128gcm"), 16);
        byte[] nonce = WebPushCrypto.hkdf(salt, ikm, label("Content-Encoding: nonce"), 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);
        int end = padded.length - 1;
        while (end >= 0 && padded[end] == 0) {
            end--;
        }
        if (end < 0 || padded[end] != 0x02) {
            throw new GeneralSecurityException("Missing last-record delimiter.");
        }
        return Arrays.copyOf(padded, end);
    }

    private static byte[] label(String value) {
        return WebPushCrypto.concat(value.getBytes(StandardCharsets.US_ASCII), new byte[] {0});
    }
}
