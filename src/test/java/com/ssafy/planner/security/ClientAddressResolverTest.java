package com.ssafy.planner.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ssafy.planner.config.AuthProperties;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientAddressResolverTest {
    @Test
    void ignoresForwardedHeaderByDefault() {
        assertEquals("203.0.113.7", resolve(List.of(), "203.0.113.7", "198.51.100.1"));
        assertEquals("203.0.113.7", resolve(List.of(""), "203.0.113.7", "198.51.100.1"));
    }

    @Test
    void ignoresForwardedHeaderFromUntrustedPeer() {
        assertEquals("203.0.113.7", resolve(List.of("10.0.0.0/8"), "203.0.113.7", "198.51.100.1"));
    }

    @Test
    void usesNearestUntrustedHopAndIgnoresSpoofedLeftValues() {
        List<String> trusted = List.of("10.0.0.0/8", " 192.0.2.10 ");
        assertEquals("198.51.100.1", resolve(trusted, "10.0.0.5", "198.51.100.1"));
        assertEquals("198.51.100.1", resolve(trusted, "10.0.0.5", "1.1.1.1, 198.51.100.1, 192.0.2.10"));
        assertEquals("198.51.100.1", resolve(trusted, "10.0.0.5", "1.1.1.1", "198.51.100.1"));
        assertEquals("198.51.100.1", resolve(trusted, "10.0.0.5", "198.51.100.1:50123"));
    }

    @Test
    void fallsBackToLastVerifiedHopWhenHeaderIsMissingOrMalformed() {
        List<String> trusted = List.of("10.0.0.0/8");
        assertEquals("10.0.0.5", resolve(trusted, "10.0.0.5"));
        assertEquals("10.0.0.5", resolve(trusted, "10.0.0.5", "198.51.100.1, unknown"));
        assertEquals("10.0.0.6", resolve(trusted, "10.0.0.5", "evil.example, 10.0.0.6"));
        assertEquals("10.0.0.5", resolve(trusted, "10.0.0.5", "198.51.100.1,"));
    }

    @Test
    void groupsIpv6BySlash64AndUnwrapsMappedIpv4() {
        String first = resolve(List.of(), "2001:db8:1:2::1");
        assertEquals(first, resolve(List.of(), "2001:db8:1:2:ffff::9%eth0"));
        assertEquals("2001:db8:1:2:0:0:0:0/64", first);
        assertEquals("203.0.113.7", resolve(List.of(), "::ffff:203.0.113.7"));
        assertEquals("2001:db8:1:2:0:0:0:0/64", resolve(List.of("::1"), "::1", "[2001:db8:1:2::1]:443"));
    }

    @Test
    void rejectsInvalidTrustedProxySettings() {
        for (String value : new String[] {"0.0.0.0/0", "::/0", "proxy.internal", "10.0.0.0/33", "10.0.0.0/x", "*"}) {
            assertThrows(IllegalStateException.class, () -> resolve(List.of(value), "10.0.0.5"), value);
        }
    }

    private static String resolve(List<String> trusted, String remote, String... forwardedFor) {
        AuthProperties properties = new AuthProperties();
        properties.setTrustedProxies(trusted);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remote);
        for (String value : forwardedFor) {
            request.addHeader("X-Forwarded-For", value);
        }
        return new ClientAddressResolver(properties).resolve(request);
    }
}
