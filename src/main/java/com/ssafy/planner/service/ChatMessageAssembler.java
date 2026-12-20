package com.ssafy.planner.service;

import com.ssafy.planner.dto.ChatMessageResponse;
import com.ssafy.planner.dto.ChatMessageResponse.SourceCredit;
import com.ssafy.planner.dto.ChatPlaceCardResponse;
import com.ssafy.planner.model.ChatPlaceRecord;
import com.ssafy.planner.model.ChatTurnRecord;
import com.ssafy.planner.repository.ChatPlaceRepository;
import com.ssafy.planner.service.ChatAnswerEngine.Recommendation;
import com.ssafy.planner.service.ChatTools.Source;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 저장한 질문과 답변을 응답으로 바꾼다. 카드는 조회할 때마다 지금 카탈로그에서 다시 만든다. */
@Component
class ChatMessageAssembler {
    private final ChatPlaceRepository placeRepository;
    private final ObjectMapper objectMapper;

    ChatMessageAssembler(ChatPlaceRepository placeRepository, ObjectMapper objectMapper) {
        this.placeRepository = placeRepository;
        this.objectMapper = objectMapper;
    }

    String writePlaces(List<Recommendation> places) {
        return objectMapper.writeValueAsString(places.stream()
                .map(place -> Map.of("id", Long.toString(place.placeId()), "reason", place.reason())).toList());
    }

    String writeNotices(Set<ChatTools.Notice> notices) {
        return objectMapper.writeValueAsString(notices.stream().map(Enum::name).toList());
    }

    String writeSources(Map<Source, Instant> sources) {
        List<Map<String, Object>> rows = new ArrayList<>();
        sources.forEach((source, issuedAt) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", source.name());
            row.put("issuedAt", issuedAt == null ? null : issuedAt.toString());
            rows.add(row);
        });
        return objectMapper.writeValueAsString(rows);
    }

    List<Recommendation> readPlaces(ChatTurnRecord turn) {
        List<Recommendation> places = new ArrayList<>();
        for (JsonNode place : objectMapper.readTree(turn.places())) {
            places.add(new Recommendation(
                    Long.parseLong(place.path("id").asString()), place.path("reason").asString("")));
        }
        return places;
    }

    List<ChatMessageResponse> toResponses(List<ChatTurnRecord> turns, LocalDate today) {
        Set<Long> ids = new LinkedHashSet<>();
        turns.forEach(turn -> readPlaces(turn).forEach(place -> ids.add(place.placeId())));
        Map<Long, ChatPlaceRecord> places = placeRepository.findActive(ids).stream()
                .collect(Collectors.toMap(ChatPlaceRecord::id, Function.identity()));
        return turns.stream().map(turn -> new ChatMessageResponse(
                Long.toString(turn.id()),
                turn.question(),
                turn.answer(),
                readPlaces(turn).stream()
                        .filter(place -> places.containsKey(place.placeId()))
                        .map(place -> card(places.get(place.placeId()), place.reason(), today))
                        .toList(),
                readNotices(turn),
                readSources(turn),
                turn.createdAt())).toList();
    }

    private List<String> readNotices(ChatTurnRecord turn) {
        List<String> notices = new ArrayList<>();
        objectMapper.readTree(turn.notices()).forEach(notice -> notices.add(notice.asString()));
        return notices;
    }

    private List<SourceCredit> readSources(ChatTurnRecord turn) {
        List<SourceCredit> sources = new ArrayList<>();
        for (JsonNode source : objectMapper.readTree(turn.sources())) {
            String code = source.path("code").asString();
            sources.add(new SourceCredit(code, label(Source.valueOf(code)),
                    source.hasNonNull("issuedAt") ? Instant.parse(source.path("issuedAt").asString()) : null));
        }
        return sources;
    }

    private static String label(Source source) {
        return switch (source) {
            case KTO_TOURAPI -> "관광정보 출처: 한국관광공사(TourAPI)";
            case KMA_SHORT_TERM -> "날씨 출처: 기상청 단기예보";
            case KMA_MID_TERM -> "날씨 출처: 기상청 중기예보";
        };
    }

    private static ChatPlaceCardResponse card(ChatPlaceRecord place, String reason, LocalDate today) {
        return new ChatPlaceCardResponse(
                Long.toString(place.id()),
                place.name(),
                Objects.toString(place.typeId(), null),
                place.typeName(),
                Long.toString(place.regionId()),
                place.regionName(),
                place.address(),
                place.imageUrl(),
                place.isFestival() ? place.eventStartDate() : null,
                place.isFestival() ? place.eventEndDate() : null,
                eventStatus(place, today),
                reason);
    }

    private static String eventStatus(ChatPlaceRecord place, LocalDate today) {
        if (!place.isFestival()) {
            return null;
        }
        if (place.eventEndDate() != null && place.eventEndDate().isBefore(today)) {
            return "ENDED";
        }
        if (!place.hasKnownPeriod()) {
            return "UNKNOWN";
        }
        return place.eventStartDate().isAfter(today) ? "UPCOMING" : "ONGOING";
    }
}
