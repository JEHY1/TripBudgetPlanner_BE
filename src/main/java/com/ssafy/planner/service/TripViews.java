package com.ssafy.planner.service;

import com.ssafy.planner.dto.PersonResponse;
import com.ssafy.planner.dto.TripResponse;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripSharingRepository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** openapi `Trip` 응답을 만든다. 보는 사람마다 {@code myRole}이 다르다(결정 D48). */
@Component
public class TripViews {
    private final TripSharingRepository sharingRepository;
    private final TripPeople tripPeople;

    TripViews(TripSharingRepository sharingRepository, TripPeople tripPeople) {
        this.sharingRepository = sharingRepository;
        this.tripPeople = tripPeople;
    }

    public TripResponse of(TripRecord trip, long viewerId, LocalDate today) {
        return list(List.of(trip), viewerId, today).get(0);
    }

    public List<TripResponse> list(List<TripRecord> trips, long viewerId, LocalDate today) {
        List<Long> ids = trips.stream().map(TripRecord::id).toList();
        Map<Long, TripSharingRepository.TripSummary> summaries = sharingRepository.summaries(ids);
        Map<Long, Map<Long, String>> masks = tripPeople.masks(ids);
        return trips.stream()
                .map(trip -> toResponse(trip, viewerId, today, summaries.get(trip.id()),
                        masks.getOrDefault(trip.id(), Map.of())))
                .toList();
    }

    static String status(TripRecord trip, LocalDate today) {
        return trip.completedAt() != null
                ? "COMPLETED"
                : trip.startDate().isAfter(today) ? "PLANNING" : "ONGOING";
    }

    private static TripResponse toResponse(
            TripRecord trip,
            long viewerId,
            LocalDate today,
            TripSharingRepository.TripSummary summary,
            Map<Long, String> masks) {
        PersonResponse owner = summary == null
                ? null
                : PersonResponse.user(summary.ownerId(), summary.ownerNickname(),
                        TripPeople.maskOf(masks, summary.ownerId(), summary.ownerLoginId()));
        return new TripResponse(
                Long.toString(trip.id()),
                trip.name(),
                trip.regionId() == null ? null : Long.toString(trip.regionId()),
                trip.startDate(),
                trip.endDate(),
                trip.budget(),
                trip.initialBudget(),
                status(trip, today),
                trip.completedAt(),
                trip.version(),
                trip.userId() == viewerId ? "OWNER" : "EDITOR",
                owner,
                summary == null ? 1 : summary.memberCount());
    }
}
