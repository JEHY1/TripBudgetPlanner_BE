package com.ssafy.planner.service;
import com.ssafy.planner.dto.TripPlaceAddRequest;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.dto.TripUpdateRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.AttractionSnapshot;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripRepository;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.databind.node.NullNode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TripServiceTest {
    private static final long USER_ID = 17L;
    private static final long TRIP_ID = 42L;
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 17);
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneId.of("Asia/Seoul"));

    private TripRepository repository;
    private TripLifecycleService lifecycleService;
    private TripIdempotencyStore idempotencyStore;
    private TripService service;

    @BeforeEach
    void setUp() {
        repository = mock(TripRepository.class);
        lifecycleService = mock(TripLifecycleService.class);
        idempotencyStore = mock(TripIdempotencyStore.class);
        service = new TripService(repository, idempotencyStore, lifecycleService, CLOCK);
        when(lifecycleService.today()).thenReturn(TODAY);
    }

    @Test
    void tripStatusChangesAtSeoulStartDateWithoutAutomaticCompletionAtEndDate() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        TripRecord activeTrip = trip(TODAY, TODAY, null);
        when(repository.findTrip(TRIP_ID, USER_ID)).thenReturn(
                Optional.of(futureTrip),
                Optional.of(futureTrip),
                Optional.of(activeTrip),
                Optional.of(activeTrip));

        assertEquals("PLANNING", service.getTrip(USER_ID, TRIP_ID).status());
        assertEquals("ONGOING", service.getTrip(USER_ID, TRIP_ID).status());
    }

    @Test
    void rejectsChangingDatesAfterTripHasStarted() {
        TripRecord activeTrip = trip(TODAY, TODAY.plusDays(2), Instant.parse("2026-12-17T00:00:00Z"));
        when(repository.lockTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(activeTrip));
        TripUpdateRequest request = new TripUpdateRequest(
                null,
                null,
                TextNode.valueOf(TODAY.plusDays(1).toString()),
                null,
                null);

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTrip(USER_ID, TRIP_ID, "\"0\"", request));

        assertEquals(409, error.status().value());
        assertEquals("TRIP_DATES_LOCKED", error.code());
    }

    @Test
    void tripPatchRequiresIfMatchBeforeLoadingTrip() {
        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTrip(
                        USER_ID,
                        TRIP_ID,
                        null,
                        new TripUpdateRequest(TextNode.valueOf("Renamed"), null, null, null, null)));

        assertEquals(428, error.status().value());
        assertEquals("PRECONDITION_REQUIRED", error.code());
    }

    @Test
    void rejectsBudgetUpdatesOutsideBudgetApi() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        when(repository.lockTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
        TripUpdateRequest request = new TripUpdateRequest(
                null,
                NullNode.getInstance(),
                null,
                null,
                NullNode.getInstance());

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTrip(USER_ID, TRIP_ID, "\"0\"", request));

        assertEquals("BUDGET_UPDATE_NOT_SUPPORTED", error.code());
    }

    @Test
    void reportsOtherUsersTripAsNotFound() {
        when(repository.findTrip(TRIP_ID, USER_ID)).thenReturn(Optional.empty());

        ApiException error = assertThrows(ApiException.class, () -> service.getTrip(USER_ID, TRIP_ID));

        assertEquals(404, error.status().value());
        assertEquals("RESOURCE_NOT_FOUND", error.code());
    }

    @Test
    void savingAttractionUsesDatabaseSnapshotWithoutAnExternalCatalogCall() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        TripRecord updatedTrip = new TripRecord(
                TRIP_ID,
                USER_ID,
                null,
                futureTrip.name(),
                futureTrip.startDate(),
                futureTrip.endDate(),
                futureTrip.budget(),
                null,
                null,
                1L);
        AttractionSnapshot attraction = new AttractionSnapshot(
                501L,
                "Garden",
                "Seoul",
                "https://images.example.test/garden.jpg",
                true);
        TripPlaceRecord savedPlace =
                new TripPlaceRecord(73L, TRIP_ID, 501L, "Garden", "Seoul", "https://images.example.test/garden.jpg",
                        null, null, 0, null);
        when(repository.lockTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
        when(repository.lockTripPlaceByAttraction(TRIP_ID, 501L)).thenReturn(Optional.empty());
        when(repository.lockAttraction(501L)).thenReturn(Optional.of(attraction));
        when(repository.createTripPlace(eq(TRIP_ID), eq(attraction), any())).thenReturn(savedPlace);
        when(repository.findTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(updatedTrip));
        when(idempotencyStore.execute(
                        eq(USER_ID),
                        eq("trip.place.add:trip:" + TRIP_ID),
                        anyString(),
                        any(),
                        anyString(),
                        any()))
                .thenAnswer(invocation -> ((Supplier<ResponseEntity<?>>) invocation.getArgument(5)).get());

        ResponseEntity<?> response = service.addTripPlace(
                USER_ID,
                TRIP_ID,
                "e7aa8379-d314-4cf8-8ba2-e3ba3ea41e45",
                new TripPlaceAddRequest(TextNode.valueOf("501")),
                "/api/v1/trips/42/places");

        assertEquals(201, response.getStatusCode().value());
        assertEquals("Garden", ((TripPlaceResponse) response.getBody()).name());
        verify(repository).lockAttraction(501L);
    }

    @Test
    void repeatedAttractionAddReturnsTheExistingSavedPlace() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        TripPlaceRecord existing =
                new TripPlaceRecord(73L, TRIP_ID, 501L, "Saved snapshot", null, null, null, null, 0, null);
        when(repository.lockTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
        when(repository.lockTripPlaceByAttraction(TRIP_ID, 501L)).thenReturn(Optional.of(existing));
        when(idempotencyStore.execute(
                        eq(USER_ID),
                        eq("trip.place.add:trip:" + TRIP_ID),
                        anyString(),
                        any(),
                        anyString(),
                        any()))
                .thenAnswer(invocation -> ((Supplier<ResponseEntity<?>>) invocation.getArgument(5)).get());

        ResponseEntity<?> response = service.addTripPlace(
                USER_ID,
                TRIP_ID,
                "e7aa8379-d314-4cf8-8ba2-e3ba3ea41e45",
                new TripPlaceAddRequest(TextNode.valueOf("501")),
                "/api/v1/trips/42/places");

        assertEquals(200, response.getStatusCode().value());
        assertEquals("Saved snapshot", ((TripPlaceResponse) response.getBody()).name());
        verify(repository, never()).lockAttraction(501L);
    }

    private static TripRecord trip(LocalDate startDate, LocalDate endDate, Instant frozenAt) {
        return new TripRecord(
                TRIP_ID,
                USER_ID,
                null,
                "Seoul trip",
                startDate,
                endDate,
                100_000L,
                frozenAt,
                null,
                0L);
    }
}
