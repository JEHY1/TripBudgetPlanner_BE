package com.ssafy.planner.external;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * 브라우저 벤더 푸시 서비스 대신 쓰는 로컬 목 서버(JDK 내장 HttpServer).
 * {@link #newSubscription()}이 브라우저 쪽 키를 만들어 두므로, 받은 메시지를 실제 브라우저처럼 복호화할 수 있다.
 */
public final class WebPushMockServer implements AutoCloseable {
    /** 브라우저 {@code PushSubscription.toJSON()}과 같은 값과, 복호화용 브라우저 개인키. */
    public record Subscription(String endpoint, String p256dh, String auth, ECPrivateKey privateKey) {
    }

    public record Request(String path, Map<String, String> headers, byte[] body) {
        public String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    public record Response(int status, String retryAfter) {
        public static Response of(int status) {
            return new Response(status, null);
        }
    }

    public record VapidKeys(String publicKey, String privateKey) {
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private volatile Function<Request, Response> handler = request -> Response.of(201);

    public WebPushMockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/push/", exchange -> {
            Map<String, String> headers = new ConcurrentHashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), values.get(0)));
            byte[] body;
            try (InputStream in = exchange.getRequestBody()) {
                body = in.readAllBytes();
            }
            Request request = new Request(exchange.getRequestURI().getPath(), headers, body);
            requests.add(request);
            Response response;
            try {
                response = handler.apply(request);
            } catch (RuntimeException exception) {
                response = Response.of(500);
            }
            if (response.retryAfter() != null) {
                exchange.getResponseHeaders().add("Retry-After", response.retryAfter());
            }
            if (response.status() == 201) {
                exchange.getResponseHeaders().add("Location", "/m/" + UUID.randomUUID());
            }
            exchange.sendResponseHeaders(response.status(), -1);
            exchange.close();
        });
        server.start();
    }

    public static VapidKeys generateVapidKeys() throws GeneralSecurityException {
        KeyPair pair = WebPushCrypto.newKeyPair();
        byte[] scalar = ((ECPrivateKey) pair.getPrivate()).getS().toByteArray();
        byte[] fixed = new byte[32];
        int start = Math.max(0, scalar.length - 32);
        System.arraycopy(scalar, start, fixed, 32 - (scalar.length - start), scalar.length - start);
        return new VapidKeys(
                WebPushCrypto.encodeBase64Url(WebPushCrypto.encode((ECPublicKey) pair.getPublic())),
                WebPushCrypto.encodeBase64Url(fixed));
    }

    /** 이 서버를 endpoint로 쓰는 새 브라우저 구독. */
    public Subscription newSubscription() throws GeneralSecurityException {
        KeyPair pair = WebPushCrypto.newKeyPair();
        byte[] auth = new byte[16];
        new SecureRandom().nextBytes(auth);
        String path = "/push/" + UUID.randomUUID();
        Subscription subscription = new Subscription(
                "http://127.0.0.1:" + server.getAddress().getPort() + path,
                WebPushCrypto.encodeBase64Url(WebPushCrypto.encode((ECPublicKey) pair.getPublic())),
                WebPushCrypto.encodeBase64Url(auth),
                (ECPrivateKey) pair.getPrivate());
        subscriptions.put(path, subscription);
        return subscription;
    }

    /** 받은 메시지를 그 구독의 브라우저 키로 복호화한다. */
    public String decrypt(Request request) throws GeneralSecurityException {
        Subscription subscription = subscriptions.get(request.path());
        return new String(WebPushTestDecryptor.decrypt(
                request.body(),
                subscription.privateKey(),
                WebPushCrypto.decodeBase64Url(subscription.p256dh()),
                WebPushCrypto.decodeBase64Url(subscription.auth())), StandardCharsets.UTF_8);
    }

    /** Authorization의 VAPID JWT 서명을 {@code k}로 검증하고 claims JSON을 돌려준다. aud가 이 서버 origin이 아니면 예외. */
    public String verifyVapid(Request request, String expectedPublicKey) throws GeneralSecurityException {
        String authorization = request.header("Authorization");
        if (authorization == null || !authorization.startsWith("vapid ")) {
            throw new GeneralSecurityException("Missing VAPID authorization.");
        }
        String token = null;
        String key = null;
        for (String part : authorization.substring(6).split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                token = trimmed.substring(2);
            } else if (trimmed.startsWith("k=")) {
                key = trimmed.substring(2);
            }
        }
        if (!expectedPublicKey.equals(key) || token == null) {
            throw new GeneralSecurityException("Unexpected VAPID key.");
        }
        String[] parts = token.split("\\.");
        if (!WebPushCrypto.verify(WebPushCrypto.publicKey(WebPushCrypto.decodeBase64Url(key)),
                (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII),
                WebPushCrypto.decodeBase64Url(parts[2]))) {
            throw new GeneralSecurityException("Invalid VAPID signature.");
        }
        String claims = new String(WebPushCrypto.decodeBase64Url(parts[1]), StandardCharsets.UTF_8);
        String origin = VapidWebPushSender.audience(URI.create(baseUrl()));
        if (!claims.contains("\"aud\":\"" + origin + "\"")) {
            throw new GeneralSecurityException("Unexpected VAPID audience: " + claims);
        }
        return claims;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void respondWith(Function<Request, Response> responder) {
        handler = responder;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public void reset() {
        requests.clear();
        handler = request -> Response.of(201);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
