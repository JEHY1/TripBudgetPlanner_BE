package com.ssafy.planner.service;
import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.dto.TripPlaceAddRequest;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.dto.TripResponse;
import com.ssafy.planner.dto.TripUpdateRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.AttractionSnapshot;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.repository.TripSharingRepository;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import tools.jackson.databind.node.StringNode;
import tools.jackson.databind.node.NullNode;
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
    private FinalReportService finalReportService;
    private ChatRepository chatRepository;
    private TripService service;

    @BeforeEach
    void setUp() {
        repository = mock(TripRepository.class);
        lifecycleService = mock(TripLifecycleService.class);
        idempotencyStore = mock(TripIdempotencyStore.class);
        finalReportService = mock(FinalReportService.class);
        chatRepository = mock(ChatRepository.class);
        TripSharingRepository sharingRepository = mock(TripSharingRepository.class);
        service = new TripService(
                repository,
                idempotencyStore,
                lifecycleService,
                finalReportService,
                new TripAccess(repository, lifecycleService),
                chatRepository,
                sharingRepository,
                new TripViews(sharingRepository, new TripPeople(sharingRepository)),
                mock(PerformanceRepository.class),
                new PerformanceProperties(true, "", "", null, null, null, null, 93, 500, 1, 1, 1),
                CLOCK);
        when(lifecycleService.today()).thenReturn(TODAY);
    }

    @Test
    void tripStatusChangesAtSeoulStartDateWithoutAutomaticCompletionAtEndDate() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        TripRecord activeTrip = trip(TODAY, TODAY, null);
        when(repository.findAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(
                Optional.of(futureTrip),
                Optional.of(futureTrip),
                Optional.of(activeTrip),
                Optional.of(activeTrip));

        assertEquals("PLANNING", service.getTrip(USER_ID, TRIP_ID).status());
        assertEquals("ONGOING", service.getTrip(USER_ID, TRIP_ID).status());
    }

    @Test
    void allowsChangingDatesAfterTripHasStarted() {
        Instant frozenAt = Instant.parse("2026-12-16T15:00:00Z");
        TripRecord activeTrip = trip(TODAY, TODAY.plusDays(2), frozenAt);
        TripRecord movedTrip = new TripRecord(
                TRIP_ID, USER_ID, null, "Seoul trip", TODAY.plusDays(1), TODAY.plusDays(2),
                100_000L, 100_000L, frozenAt, null, 1L);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(
                Optional.of(activeTrip), Optional.of(activeTrip), Optional.of(movedTrip));
        when(repository.findAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(movedTrip));
        when(repository.hasVisitOutsideDates(TRIP_ID, TODAY.plusDays(1), TODAY.plusDays(2))).thenReturn(false);
        when(repository.updateTrip(
                        eq(TRIP_ID), eq(0L), eq("Seoul trip"), eq(null),
                        eq(TODAY.plusDays(1)), eq(TODAY.plusDays(2)), any()))
                .thenReturn(1);
        TripUpdateRequest request = new TripUpdateRequest(
                null,
                null,
                StringNode.valueOf(TODAY.plusDays(1).toString()),
                null,
                null);

        TripResponse response = service.updateTrip(USER_ID, TRIP_ID, "\"0\"", request);

        assertEquals("PLANNING", response.status());
        assertEquals(TODAY.plusDays(1), response.startDate());
        assertEquals(100_000L, response.initialBudget());
    }

    @Test
    void rejectsDateChangeThatLeavesVisitsOutsideThePeriod() {
        TripRecord activeTrip = trip(TODAY, TODAY.plusDays(2), Instant.parse("2026-12-16T15:00:00Z"));
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(activeTrip));
        when(repository.hasVisitOutsideDates(TRIP_ID, TODAY, TODAY.plusDays(1))).thenReturn(true);
        TripUpdateRequest request = new TripUpdateRequest(
                null,
                null,
                null,
                StringNode.valueOf(TODAY.plusDays(1).toString()),
                null);

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTrip(USER_ID, TRIP_ID, "\"0\"", request));

        assertEquals(409, error.status().value());
        assertEquals("TRIP_DATES_CONFLICT_WITH_VISITS", error.code());
        verify(repository, never()).updateTrip(
                anyLong(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void stillRejectsCompletingTripBeforeStart() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));

        ApiException error = assertThrows(ApiException.class, () -> service.completeTrip(USER_ID, TRIP_ID));

        assertEquals(409, error.status().value());
        assertEquals("TRIP_NOT_STARTED", error.code());
    }

    @Test
    void completingTripCreatesFinalReportInSameCall() {
        TripRecord activeTrip = trip(TODAY.minusDays(1), TODAY, Instant.parse("2026-12-15T15:00:00Z"));
        TripRecord completedTrip = new TripRecord(
                TRIP_ID, USER_ID, null, "Seoul trip", TODAY.minusDays(1), TODAY,
                100_000L, 100_000L, activeTrip.initialPlanFrozenAt(), Instant.parse("2026-12-17T00:00:00Z"), 1L);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(
                Optional.of(activeTrip), Optional.of(activeTrip), Optional.of(completedTrip));

        TripResponse response = service.completeTrip(USER_ID, TRIP_ID);

        assertEquals("COMPLETED", response.status());
        verify(repository).completeTrip(eq(TRIP_ID), any());
        verify(finalReportService).save(completedTrip, TODAY);
    }

    @Test
    void completingAlreadyCompletedTripDoesNotTouchFinalReport() {
        TripRecord completedTrip = new TripRecord(
                TRIP_ID, USER_ID, null, "Seoul trip", TODAY.minusDays(1), TODAY,
                100_000L, 100_000L, Instant.parse("2026-12-15T15:00:00Z"), Instant.parse("2026-12-16T00:00:00Z"), 1L);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(completedTrip));

        service.completeTrip(USER_ID, TRIP_ID);

        verify(finalReportService, never()).save(any(), any());
        verify(repository, never()).completeTrip(anyLong(), any());
    }

    @Test
    void removingTripPlaceWithoutIfMatchIsRejectedBeforeLocking() {
        ApiException error = assertThrows(
                ApiException.class, () -> service.removeTripPlace(USER_ID, TRIP_ID, 5L, null));

        assertEquals(428, error.status().value());
        verify(repository, never()).lockAccessibleTrip(anyLong(), anyLong());
        verify(repository, never()).removeTripPlace(anyLong(), anyLong(), any());
    }

    @Test
    void tripResponseIncludesInitialBudget() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        when(repository.findAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));

        assertEquals(100_000L, service.getTrip(USER_ID, TRIP_ID).initialBudget());
    }

    @Test
    void deleteTripRequiresIfMatch() {
        ApiException error = assertThrows(ApiException.class, () -> service.deleteTrip(USER_ID, TRIP_ID, null));

        assertEquals(428, error.status().value());
        assertEquals("PRECONDITION_REQUIRED", error.code());
        verify(repository, never()).lockAccessibleTrip(anyLong(), anyLong());
    }

    @Test
    void deleteTripRejectsStaleVersion() {
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID))
                .thenReturn(Optional.of(trip(TODAY.plusDays(1), TODAY.plusDays(2), null)));

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.deleteTrip(USER_ID, TRIP_ID, "\"5\""));

        assertEquals(412, error.status().value());
        assertEquals("VERSION_CONFLICT", error.code());
        verify(repository, never()).softDeleteTrip(anyLong(), anyLong(), any());
        verify(chatRepository, never()).deleteTripConversations(anyLong());
    }

    @Test
    void deleteTripOfOtherUserOrAlreadyDeletedIsNotFound() {
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.empty());

        ApiException error = assertThrows(
                ApiException.class,
                () -> service.deleteTrip(USER_ID, TRIP_ID, "\"0\""));

        assertEquals(404, error.status().value());
        assertEquals("RESOURCE_NOT_FOUND", error.code());
    }

    @Test
    void deleteTripSoftDeletesCompletedTripToo() {
        TripRecord completed = new TripRecord(
                TRIP_ID, USER_ID, null, "Seoul trip", TODAY.minusDays(3), TODAY.minusDays(1),
                100_000L, 100_000L, Instant.parse("2026-12-13T15:00:00Z"),
                Instant.parse("2026-12-16T15:00:00Z"), 3L);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(completed));
        when(repository.softDeleteTrip(eq(TRIP_ID), eq(3L), any())).thenReturn(1);

        service.deleteTrip(USER_ID, TRIP_ID, "\"3\"");

        verify(repository).softDeleteTrip(eq(TRIP_ID), eq(3L), any());
        verify(chatRepository).deleteTripConversations(TRIP_ID);
    }

    @Test
    void tripPatchRequiresIfMatchBeforeLoadingTrip() {
        ApiException error = assertThrows(
                ApiException.class,
                () -> service.updateTrip(
                        USER_ID,
                        TRIP_ID,
                        null,
                        new TripUpdateRequest(StringNode.valueOf("Renamed"), null, null, null, null)));

        assertEquals(428, error.status().value());
        assertEquals("PRECONDITION_REQUIRED", error.code());
    }

    @Test
    void rejectsBudgetUpdatesOutsideBudgetApi() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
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
        when(repository.findAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.empty());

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
                futureTrip.initialBudget(),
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
                new TripPlaceRecord(73L, TRIP_ID, 501L, null, "Garden", "Seoul", "https://images.example.test/garden.jpg",
                        null, null, 0, null);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
        when(repository.findTripPlaceByAttraction(TRIP_ID, 501L)).thenReturn(Optional.empty());
        when(repository.lockAttraction(501L)).thenReturn(Optional.of(attraction));
        when(repository.createTripPlace(eq(TRIP_ID), eq(attraction), any())).thenReturn(savedPlace);
        when(repository.findAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(updatedTrip));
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
                new TripPlaceAddRequest(StringNode.valueOf("501"), null),
                "/api/v1/trips/42/places");

        assertEquals(201, response.getStatusCode().value());
        assertEquals("Garden", ((TripPlaceResponse) response.getBody()).name());
        verify(repository).lockAttraction(501L);
    }

    @Test
    void repeatedAttractionAddReturnsTheExistingSavedPlace() {
        TripRecord futureTrip = trip(TODAY.plusDays(1), TODAY.plusDays(2), null);
        TripPlaceRecord existing =
                new TripPlaceRecord(73L, TRIP_ID, 501L, null, "Saved snapshot", null, null, null, null, 0, null);
        when(repository.lockAccessibleTrip(TRIP_ID, USER_ID)).thenReturn(Optional.of(futureTrip));
        when(repository.findTripPlaceByAttraction(TRIP_ID, 501L)).thenReturn(Optional.of(existing));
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
                new TripPlaceAddRequest(StringNode.valueOf("501"), null),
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
                100_000L,
                frozenAt,
                null,
                0L);
    }
}
