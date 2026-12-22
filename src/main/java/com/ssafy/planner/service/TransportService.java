package com.ssafy.planner.service;

import com.ssafy.planner.config.TourApiProperties;
import com.ssafy.planner.config.TransportProperties;
import com.ssafy.planner.dto.PriceSourcesResponse;
import com.ssafy.planner.dto.PriceSourcesResponse.BookingLink;
import com.ssafy.planner.dto.PriceSourcesResponse.Performance;
import com.ssafy.planner.dto.PriceSourcesResponse.PlaceFee;
import com.ssafy.planner.dto.PriceSourcesResponse.Status;
import com.ssafy.planner.dto.PriceSourcesResponse.Transport;
import com.ssafy.planner.dto.TransportNodeResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.TransportMode;
import com.ssafy.planner.repository.TransportNodeRepository;

import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Service;

/** 교통수단별 상태와 예매 링크, 터미널·역 검색(결정 D44, D45). */
@Service
public class TransportService {
    private static final int MAX_NODES = 30;

    private final TransportProperties properties;
    private final TransportNodeRepository nodes;
    private final TransportCaller caller;
    private final PerformanceService performanceService;
    private final TourApiProperties tourApiProperties;

    TransportService(
            TransportProperties properties,
            TransportNodeRepository nodes,
            TransportCaller caller,
            PerformanceService performanceService,
            TourApiProperties tourApiProperties) {
        this.properties = properties;
        this.nodes = nodes;
        this.caller = caller;
        this.performanceService = performanceService;
        this.tourApiProperties = tourApiProperties;
    }

    public PriceSourcesResponse priceSources() {
        return new PriceSourcesResponse(
                Arrays.stream(TransportMode.values()).map(this::source).toList(),
                new Performance(performanceService.available() ? Status.AVAILABLE : Status.UNAVAILABLE),
                new PlaceFee(tourApiProperties.isFeeEnabled() ? Status.AVAILABLE : Status.UNAVAILABLE));
    }

    public List<TransportNodeResponse> searchNodes(long userId, TransportMode mode, String keyword) {
        if (!mode.comparable()) {
            throw ApiException.badRequest(
                    "TRANSPORT_MODE_NOT_SUPPORTED", "운임을 비교하지 않는 교통수단입니다. 예매처에서 확인한 금액을 직접 넣어 주세요.");
        }
        if (!properties.enabled()) {
            throw ApiException.priceSourceUnavailable();
        }
        caller.requireRequestAllowed(userId);
        return nodes.search(mode, keyword.strip(), MAX_NODES).stream().map(TransportNodeResponse::of).toList();
    }

    private Transport source(TransportMode mode) {
        if (!mode.comparable()) {
            return new Transport(mode, Status.LINK_ONLY, null, bookingLinks(mode));
        }
        boolean available = properties.enabled() && properties.hasServiceKey();
        return new Transport(
                mode,
                available ? Status.AVAILABLE : Status.UNAVAILABLE,
                available ? properties.searchableDays(mode) : null,
                bookingLinks(mode));
    }

    /** 운영사의 공식 예매처(가이드 P10, 제휴 없음). 이름이나 주소가 바뀌면 여기를 고친다. */
    private static List<BookingLink> bookingLinks(TransportMode mode) {
        return switch (mode) {
            case EXPRESS_BUS -> List.of(new BookingLink("고속버스통합예매", "https://www.kobus.co.kr"));
            case INTERCITY_BUS -> List.of(
                    new BookingLink("시외버스 통합예매시스템", "https://txbus.t-money.co.kr"),
                    new BookingLink("버스타고", "https://www.bustago.or.kr"));
            case TRAIN -> List.of(new BookingLink("코레일", "https://www.korail.com"));
            case FLIGHT -> List.of(
                    new BookingLink("대한항공", "https://www.koreanair.com"),
                    new BookingLink("제주항공", "https://www.jejuair.net"),
                    new BookingLink("진에어", "https://www.jinair.com"),
                    new BookingLink("에어부산", "https://www.airbusan.com"),
                    new BookingLink("에어서울", "https://flyairseoul.com"),
                    new BookingLink("이스타항공", "https://www.eastarjet.com"),
                    new BookingLink("트리니티항공", "https://www.trinityairways.com"),
                    new BookingLink("파라타항공", "https://www.parataair.com"),
                    new BookingLink("섬에어", "https://www.sumair.kr"));
        };
    }
}
