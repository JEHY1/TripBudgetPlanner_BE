package com.ssafy.planner.external;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebPushCryptoTest {
    /** RFC 8291 부록 A의 값. */
    private static final String AS_PRIVATE = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw";
    private static final String AS_PUBLIC =
            "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8";
    private static final String UA_PRIVATE = "q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94";
    private static final String UA_PUBLIC =
            "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4";
    private static final String AUTH_SECRET = "BTBZMqHH6r4Tts7J_aSIgg";
    private static final String SALT = "DGv6ra1nlYgDCS1FRnbzlw";
    private static final String PLAINTEXT = "When I grow up, I want to be a watermelon";
    private static final String EXPECTED =
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8w"
                    + "EqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN";

    @Test
    void encryptMatchesRfc8291AppendixA() throws GeneralSecurityException {
        KeyPair server = new KeyPair(
                WebPushCrypto.publicKey(WebPushCrypto.decodeBase64Url(AS_PUBLIC)),
                WebPushCrypto.privateKey(WebPushCrypto.decodeBase64Url(AS_PRIVATE)));

        byte[] body = WebPushCrypto.encrypt(
                PLAINTEXT.getBytes(StandardCharsets.UTF_8),
                WebPushCrypto.decodeBase64Url(UA_PUBLIC),
                WebPushCrypto.decodeBase64Url(AUTH_SECRET),
                server,
                WebPushCrypto.decodeBase64Url(SALT));

        assertEquals(EXPECTED, WebPushCrypto.encodeBase64Url(body));
    }

    @Test
    void randomEncryptionDecryptsWithUserAgentKeys() throws GeneralSecurityException {
        KeyPair userAgent = WebPushCrypto.newKeyPair();
        byte[] auth = new byte[16];
        new java.security.SecureRandom().nextBytes(auth);
        byte[] uaPublic = WebPushCrypto.encode((ECPublicKey) userAgent.getPublic());

        byte[] body = WebPushCrypto.encrypt("{\"v\":1}".getBytes(StandardCharsets.UTF_8), uaPublic, auth);

        assertArrayEquals("{\"v\":1}".getBytes(StandardCharsets.UTF_8),
                WebPushTestDecryptor.decrypt(body, (ECPrivateKey) userAgent.getPrivate(), uaPublic, auth));
    }

    @Test
    void decryptorReadsRfcVector() throws GeneralSecurityException {
        byte[] plaintext = WebPushTestDecryptor.decrypt(
                WebPushCrypto.decodeBase64Url(EXPECTED),
                WebPushCrypto.privateKey(WebPushCrypto.decodeBase64Url(UA_PRIVATE)),
                WebPushCrypto.decodeBase64Url(UA_PUBLIC),
                WebPushCrypto.decodeBase64Url(AUTH_SECRET));
        assertEquals(PLAINTEXT, new String(plaintext, StandardCharsets.UTF_8));
    }

    @Test
    void vapidJwtVerifiesWithPublicKey() throws GeneralSecurityException {
        KeyPair vapid = WebPushCrypto.newKeyPair();
        String jwt = WebPushCrypto.vapidJwt("https://push.example", "mailto:ops@example.com",
                Instant.parse("2026-12-18T00:00:00Z"), (ECPrivateKey) vapid.getPrivate());
        String[] parts = jwt.split("\\.");
        assertEquals(3, parts.length);
        assertEquals(64, WebPushCrypto.decodeBase64Url(parts[2]).length);
        assertTrue(WebPushCrypto.verify((ECPublicKey) vapid.getPublic(),
                (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII),
                WebPushCrypto.decodeBase64Url(parts[2])));
        assertEquals("{\"aud\":\"https://push.example\",\"exp\":1797552000,\"sub\":\"mailto:ops@example.com\"}",
                new String(WebPushCrypto.decodeBase64Url(parts[1]), StandardCharsets.UTF_8));
    }

    @Test
    void rejectsInvalidKeys() {
        assertThrows(GeneralSecurityException.class, () -> WebPushCrypto.publicKey(new byte[64]));
        byte[] offCurve = new byte[65];
        offCurve[0] = 0x04;
        offCurve[64] = 1;
        assertThrows(GeneralSecurityException.class, () -> WebPushCrypto.encrypt(
                new byte[1], offCurve, new byte[16], WebPushCrypto.newKeyPair(), new byte[16]));
        assertThrows(GeneralSecurityException.class, () -> WebPushCrypto.encrypt(
                new byte[WebPushCrypto.MAX_PLAINTEXT + 1], new byte[65], new byte[16]));
    }
}
