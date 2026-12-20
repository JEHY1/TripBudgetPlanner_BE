package com.ssafy.planner.external;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** 실제 TourAPI 대신 쓰는 로컬 HTTP 목 서버(JDK 내장 HttpServer). */
public final class TourApiMockServer implements AutoCloseable {
    public record Request(String operation, Map<String, String> params, String rawQuery) {
    }

    public record Response(int status, String body) {
        public static Response json(String body) {
            return new Response(200, body);
        }
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Request, Response> handler = request -> new Response(500, "");

    public TourApiMockServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String rawQuery = exchange.getRequestURI().getRawQuery();
            Request request = new Request(path.substring(path.lastIndexOf('/') + 1), parse(rawQuery), rawQuery);
            requests.add(request);
            Response response;
            try {
                response = handler.apply(request);
            } catch (RuntimeException exception) {
                response = new Response(500, "");
            }
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json;charset=UTF-8");
            exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            }
            exchange.close();
        });
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/B551011/KorService2";
    }

    public void handler(Function<Request, Response> handler) {
        this.handler = handler;
    }

    public List<Request> requests() {
        return requests;
    }

    public void reset() {
        requests.clear();
        handler = request -> new Response(500, "");
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static Map<String, String> parse(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            params.put(URLDecoder.decode(name, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return params;
    }

    /** 정상 응답 본문. items가 비어 있으면 실제 API처럼 `"items": ""`로 준다. */
    public static String okBody(int pageNo, int numOfRows, int totalCount, String itemsJson) {
        String items = itemsJson == null ? "\"\"" : "{\"item\": " + itemsJson + "}";
        return """
                {"response": {"header": {"resultCode": "0000", "resultMsg": "OK"},
                 "body": {"items": %s, "numOfRows": %d, "pageNo": %d, "totalCount": %d}}}
                """.formatted(items, numOfRows, pageNo, totalCount);
    }

    public static String item(String contentId, String title, String lDongRegnCd, String showflag) {
        return item(contentId, "12", title, lDongRegnCd, showflag);
    }

    public static String item(String contentId, String contentTypeId, String title, String lDongRegnCd, String showflag) {
        return """
                {"addr1": "서울특별시 중구 세종대로 99", "addr2": "(정동)", "contentid": "%s", "contenttypeid": "%s",
                 "createdtime": "20071106103018", "firstimage": "http://tong.visitkorea.or.kr/cms/resource/53/%s_image2_1.jpg",
                 "firstimage2": "", "cpyrhtDivCd": "Type1", "mapx": "126.97", "mapy": "37.56", "mlevel": "6",
                 "modifiedtime": "20250415091813", "tel": "", "title": "%s", "zipcode": "04519", "showflag": "%s",
                 "lDongRegnCd": "%s", "lDongSignguCd": "140", "lclsSystm1": "HS", "lclsSystm2": "HS01", "lclsSystm3": "HS010100"}
                """.formatted(contentId, contentTypeId, contentId, title, showflag, lDongRegnCd);
    }

    public static String festival(String contentId, String startDate, String endDate) {
        return """
                {"contentid": "%s", "contenttypeid": "15", "title": "축제", "eventstartdate": "%s", "eventenddate": "%s",
                 "mapx": "126.83214572562274", "mapy": "37.52822008764788", "progresstype": "", "festivaltype": ""}
                """.formatted(contentId, startDate, endDate);
    }

    public static String gatewayError(String reasonCode, String authMsg) {
        return "<OpenAPI_ServiceResponse><cmmMsgHeader><errMsg>SERVICE ERROR</errMsg><returnAuthMsg>" + authMsg
                + "</returnAuthMsg><returnReasonCode>" + reasonCode + "</returnReasonCode></cmmMsgHeader></OpenAPI_ServiceResponse>";
    }
}
