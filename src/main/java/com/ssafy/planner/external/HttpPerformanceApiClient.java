package com.ssafy.planner.external;

import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.external.PerformanceApiException.Kind;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** 응답은 XML뿐이다. 주소에 서비스 키가 있으므로 주소, 응답 본문, 원인 예외를 밖으로 내보내지 않는다. */
public class HttpPerformanceApiClient implements PerformanceApiClient {
    private static final String NO_DATA = "03";
    private static final String QUOTA = "22";
    private static final String RATE_LIMITED = "23";
    private static final Set<String> AUTH_CODES = Set.of("20", "21", "30", "31", "32", "33");
    private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final HttpClient httpClient;
    private final PerformanceProperties properties;

    public HttpPerformanceApiClient(HttpClient httpClient, PerformanceProperties properties) {
        this.httpClient = httpClient;
        this.properties = properties;
    }

    @Override
    public ListPage list(LocalDate from, LocalDate to, int page) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("PageNo", Integer.toString(page));
        params.put("numOfrows", Integer.toString(properties.listPageSize()));
        params.put("serviceTp", "A");
        params.put("from", DATE.format(from));
        params.put("to", DATE.format(to));
        Document document = call("period2", params);
        if (document == null) {
            return new ListPage(List.of(), 0);
        }
        int total;
        try {
            total = Integer.parseInt(String.valueOf(text(document.getDocumentElement(), "totalCount")));
        } catch (NumberFormatException exception) {
            throw new PerformanceApiException(Kind.TEMPORARY, "MISSING_TOTAL_COUNT");
        }
        return new ListPage(
                items(document).stream()
                        .map(item -> new Item(
                                text(item, "seq"), text(item, "title"), text(item, "startDate"), text(item, "endDate"),
                                text(item, "place"), text(item, "realmName"), text(item, "area"),
                                text(item, "sigungu")))
                        .toList(),
                total);
    }

    @Override
    public Optional<Detail> detail(String externalId) {
        Document document = call("detail2", Map.of("seq", externalId));
        if (document == null) {
            return Optional.empty();
        }
        if (document.getElementsByTagName("items").getLength() == 0) {
            throw new PerformanceApiException(Kind.TEMPORARY, "MISSING_ITEMS");
        }
        return items(document).stream()
                .filter(item -> externalId.equals(text(item, "seq")))
                .findFirst()
                .map(item -> new Detail(text(item, "price"), text(item, "url")));
    }

    /** 결과가 없다는 코드면 null. */
    private Document call(String operation, Map<String, String> params) {
        if (!properties.hasServiceKey()) {
            throw new PerformanceApiException(Kind.AUTH, "NO_SERVICE_KEY");
        }
        HttpResponse<byte[]> response = send(request(operation, params));
        Document document;
        try {
            document = parse(response.body());
        } catch (SAXException | IOException exception) {
            throw response.statusCode() == 200
                    ? new PerformanceApiException(Kind.TEMPORARY, "INVALID_XML")
                    : classifyStatus(response.statusCode());
        }
        // 게이트웨이 오류는 다른 모양의 XML이고 HTTP 상태보다 자세한 코드가 들어 있다
        String code = text(document.getDocumentElement(), "returnReasonCode");
        if (code == null) {
            code = text(document.getDocumentElement(), "resultCode");
        }
        if (code == null || !code.matches("[0-9]{1,4}")) {
            throw response.statusCode() == 200
                    ? new PerformanceApiException(Kind.TEMPORARY, "MISSING_RESULT_CODE")
                    : classifyStatus(response.statusCode());
        }
        code = code.length() >= 2 ? code.substring(code.length() - 2) : "0" + code;
        if (NO_DATA.equals(code)) {
            return null;
        }
        if (!"00".equals(code)) {
            throw classify(code);
        }
        if (response.statusCode() != 200) {
            throw classifyStatus(response.statusCode());
        }
        return document;
    }

    /** 응답 본문까지 callTimeout 안에 받는다. HttpRequest.timeout은 헤더가 올 때까지만 잰다. */
    private HttpResponse<byte[]> send(HttpRequest request) {
        CompletableFuture<HttpResponse<byte[]>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return future.get(properties.callTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new PerformanceApiException(Kind.TEMPORARY, "TIMEOUT");
        } catch (ExecutionException exception) {
            throw new PerformanceApiException(
                    Kind.TEMPORARY, "IO_" + exception.getCause().getClass().getSimpleName());
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new PerformanceApiException(Kind.TEMPORARY, "INTERRUPTED");
        }
    }

    private HttpRequest request(String operation, Map<String, String> params) {
        String key = properties.serviceKey().strip();
        // 포털의 "Encoding" 키(이미 %인코딩됨)는 그대로, "Decoding" 키는 인코딩해서 보낸다
        StringBuilder url = new StringBuilder(properties.baseUrl()).append('/').append(operation)
                .append("?serviceKey=").append(key.contains("%") ? key : encode(key));
        params.forEach((name, value) -> url.append('&').append(name).append('=').append(encode(value)));
        try {
            return HttpRequest.newBuilder(URI.create(url.toString())).header("Accept", "application/xml").GET().build();
        } catch (IllegalArgumentException exception) {
            // 이 예외의 메시지에는 키가 든 주소가 들어 있다
            throw new PerformanceApiException(Kind.AUTH, "MALFORMED_REQUEST");
        }
    }

    /** DTD를 거부해 외부 엔티티와 엔티티 확장을 막는다. */
    private static Document parse(byte[] body) throws SAXException, IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            // 기본 처리기는 잘못된 XML을 표준 오류로 찍는다
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new ByteArrayInputStream(body));
        } catch (ParserConfigurationException exception) {
            throw new IllegalStateException("Secure XML parser is not available.", exception);
        }
    }

    private static List<Element> items(Document document) {
        NodeList nodes = document.getElementsByTagName("item");
        List<Element> items = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            items.add((Element) nodes.item(i));
        }
        return items;
    }

    private static String text(Element parent, String name) {
        Node node = parent.getElementsByTagName(name).item(0);
        if (node == null) {
            return null;
        }
        String text = node.getTextContent().strip();
        return text.isEmpty() ? null : text;
    }

    private static PerformanceApiException classify(String code) {
        Kind kind = switch (code) {
            case RATE_LIMITED -> Kind.RATE_LIMITED;
            case QUOTA -> Kind.QUOTA;
            default -> AUTH_CODES.contains(code) ? Kind.AUTH : Kind.TEMPORARY;
        };
        return new PerformanceApiException(kind, code);
    }

    private static PerformanceApiException classifyStatus(int status) {
        Kind kind = switch (status) {
            case 429 -> Kind.RATE_LIMITED;
            case 401, 403 -> Kind.AUTH;
            default -> Kind.TEMPORARY;
        };
        return new PerformanceApiException(kind, "HTTP_" + status);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
