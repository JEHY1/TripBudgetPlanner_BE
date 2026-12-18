package com.ssafy.planner.security;

import com.ssafy.planner.config.AuthProperties;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 로그인 IP 한도에 쓸 클라이언트 주소를 정한다(결정 D25).
 *
 * <p>기본은 TCP로 직접 연결한 주소(`getRemoteAddr()`)이고 X-Forwarded-For는 무시한다. 직접 연결한 쪽이
 * `ssafy.auth.trusted-proxies`에 있을 때만 헤더를 오른쪽(가장 가까운 프록시가 붙인 값)부터 읽어, 신뢰 프록시가 아닌
 * 첫 주소를 쓴다. 왼쪽 값은 클라이언트가 지어낼 수 있으므로 쓰지 않는다.
 *
 * <p>IPv6는 한 가입자가 보통 /64 전체를 쓰므로 /64로 묶는다(주소를 바꿔 한도를 피하지 못하게).
 */
@Component
public class ClientAddressResolver {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientAddressResolver.class);
    private static final String FORWARDED_FOR = "X-Forwarded-For";
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]*:[0-9a-fA-F:.]*");

    private final List<Network> trustedProxies;
    private final AtomicBoolean ignoredHeaderWarned = new AtomicBoolean();

    ClientAddressResolver(AuthProperties properties) {
        this.trustedProxies = properties.getTrustedProxies().stream()
                .map(String::strip)
                .filter(value -> !value.isEmpty())
                .map(Network::parse)
                .toList();
        LOGGER.info("X-Forwarded-For 신뢰 프록시 설정: {}건", trustedProxies.size());
    }

    public String resolve(HttpServletRequest request) {
        Optional<InetAddress> remote = parseAddress(request.getRemoteAddr());
        if (remote.isEmpty()) {
            return "unknown";
        }
        InetAddress client = remote.get();
        List<String> forwarded = forwardedFor(request);
        if (!isTrusted(client)) {
            if (trustedProxies.isEmpty() && !forwarded.isEmpty() && ignoredHeaderWarned.compareAndSet(false, true)) {
                LOGGER.warn("X-Forwarded-For가 왔지만 신뢰 프록시(AUTH_TRUSTED_PROXIES)가 없어 무시합니다. "
                        + "리버스 프록시 뒤라면 모든 사용자가 로그인 IP 한도 하나를 함께 씁니다.");
            }
            return key(client);
        }
        for (int index = forwarded.size() - 1; index >= 0; index--) {
            Optional<InetAddress> hop = parseAddress(forwarded.get(index));
            if (hop.isEmpty()) {
                break; // 형식이 틀린 값의 왼쪽은 믿을 근거가 없다. 마지막으로 확인한 주소를 쓴다.
            }
            client = hop.get();
            if (!isTrusted(client)) {
                break;
            }
        }
        return key(client);
    }

    private boolean isTrusted(InetAddress address) {
        return trustedProxies.stream().anyMatch(network -> network.contains(address));
    }

    private static List<String> forwardedFor(HttpServletRequest request) {
        List<String> hops = new ArrayList<>();
        for (String header : Collections.list(request.getHeaders(FORWARDED_FOR))) {
            hops.addAll(Arrays.asList(header.split(",", -1)));
        }
        return hops;
    }

    private static String key(InetAddress address) {
        if (address instanceof Inet4Address) {
            return address.getHostAddress();
        }
        byte[] prefix = Arrays.copyOf(Arrays.copyOf(address.getAddress(), 8), 16);
        try {
            return InetAddress.getByAddress(prefix).getHostAddress() + "/64";
        } catch (UnknownHostException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** IP 리터럴만 받는다(호스트 이름은 DNS를 조회하지 않고 거절). `1.2.3.4:5678`, `[::1]:5678`, 존 ID를 허용한다. */
    private static Optional<InetAddress> parseAddress(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = raw.strip();
        if (value.startsWith("[") && value.indexOf(']') > 0) {
            value = value.substring(1, value.indexOf(']'));
        } else if (value.indexOf(':') >= 0 && value.indexOf(':') == value.lastIndexOf(':')) {
            value = value.substring(0, value.indexOf(':'));
        }
        int zone = value.indexOf('%');
        if (zone >= 0) {
            value = value.substring(0, zone);
        }
        if (!IPV4.matcher(value).matches() && !IPV6.matcher(value).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.getByName(value));
        } catch (UnknownHostException exception) {
            return Optional.empty();
        }
    }

    private record Network(byte[] address, int prefixLength) {
        static Network parse(String value) {
            int slash = value.indexOf('/');
            InetAddress parsed = parseAddress(slash < 0 ? value : value.substring(0, slash))
                    .orElseThrow(() -> invalid(value));
            byte[] bytes = parsed.getAddress();
            int prefix = bytes.length * 8;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(value.substring(slash + 1));
                } catch (NumberFormatException exception) {
                    throw invalid(value);
                }
            }
            // /0은 누구나 헤더로 IP를 정할 수 있게 되므로 막는다.
            if (prefix < 1 || prefix > bytes.length * 8) {
                throw invalid(value);
            }
            return new Network(bytes, prefix);
        }

        boolean contains(InetAddress candidate) {
            byte[] other = candidate.getAddress();
            if (other.length != address.length) {
                return false;
            }
            for (int bit = 0; bit < prefixLength; bit++) {
                int mask = 0x80 >> (bit % 8);
                if ((address[bit / 8] & mask) != (other[bit / 8] & mask)) {
                    return false;
                }
            }
            return true;
        }

        private static IllegalStateException invalid(String value) {
            return new IllegalStateException(
                    "AUTH_TRUSTED_PROXIES must contain IP addresses or CIDR blocks (not /0): " + value);
        }
    }
}
