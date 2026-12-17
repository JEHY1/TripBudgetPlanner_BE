package com.ssafy.planner.service;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class TripIdempotencyCryptoTest {
    private final TripIdempotencyCrypto crypto =
            new TripIdempotencyCrypto("this-is-a-test-only-secret-with-more-than-32-bytes");

    @Test
    void encryptedResponseRoundTripsAndUsesFreshNonce() {
        byte[] response = "{\"id\":\"42\"}".getBytes(StandardCharsets.UTF_8);

        byte[] first = crypto.encrypt(response);
        byte[] second = crypto.encrypt(response);

        assertArrayEquals(response, crypto.decrypt(first));
        assertFalse(Arrays.equals(first, second));
    }

    @Test
    void hmacDigestIsStableButScopedToItsInput() {
        assertArrayEquals(crypto.digest("scope:key"), crypto.digest("scope:key"));
        assertFalse(Arrays.equals(crypto.digest("scope:key"), crypto.digest("other:key")));
    }
}
