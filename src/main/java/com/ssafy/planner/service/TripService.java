package com.ssafy.planner.service;
import com.ssafy.planner.config.PerformanceProperties;
import com.ssafy.planner.dto.PerformanceDetailResponse;
import com.ssafy.planner.dto.RegionResponse;
import com.ssafy.planner.dto.TripCreateRequest;
import com.ssafy.planner.dto.TripPageResponse;
import com.ssafy.planner.dto.TripPlaceAddRequest;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.dto.TripPlaceUpdateRequest;
import com.ssafy.planner.dto.TripResponse;
import com.ssafy.planner.dto.TripUpdateRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.model.AttractionSnapshot;
import com.ssafy.planner.model.PerformanceRecord;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ChatRepository;
import com.ssafy.planner.repository.PerformanceRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripRepository;
import com.ssafy.planner.repository.TripSharingRepository;

import tools.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TripService {
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final String IF_MATCH_PATTERN = "^\"([0-9]+)\"$";

    private final TripRepository repository;
    private final TripIdempotencyStore idempotencyStore;
    private final TripLifecycleService lifecycleService;
    private final FinalReportService finalReportService;
    private final TripAccess tripAccess;
    private final ChatRepository chatRepository;
    private final TripSharingRepository sharingRepository;
    private final PerformanceRepository performanceRepository;
    private final PerformanceProperties performanceProperties;
    private final Clock clock;

    public TripService(
            TripRepository repository,
            TripIdempotencyStore idempotencyStore,
            TripLifecycleService lifecycleService,
            FinalReportService finalReportService,
            TripAccess tripAccess,
            ChatRepository chatRepository,
            TripSharingRepository sharingRepository,
            PerformanceRepository performanceRepository,
            PerformanceProperties performanceProperties,
            Clock clock) {
        this.repository = repository;
        this.idempotencyStore = idempotencyStore;
        this.lifecycleService = lifecycleService;
        this.finalReportService = finalReportService;
        this.tripAccess = tripAccess;
        this.chatRepository = chatRepository;
        this.sharingRepository = sharingRepository;
        this.performanceRepository = performanceRepository;
        this.performanceProperties = performanceProperties;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<RegionResponse> listRegions() {
        return repository.listRegions().stream()
                .map(region -> new RegionResponse(
                        Long.toString(region.id()),
                        region.code(),
                        region.name(),
                        region.parentId() == null ? null : Long.toString(region.parentId())))
                .toList();
    }

    public ResponseEntity<?> createTrip(
            long userId,
            String idempotencyKey,
            TripCreateRequest request,
            String requestPath) {
        if (request.initialBudget() != null) {
            throw ApiException.badRequest("INITIAL_BUDGET_SERVER_MANAGED", "initialBudget은 요청할 수 없습니다.");
        }
        String scope = "trip.create:user:" + userId;
        return idempotencyStore.execute(
                userId,
                scope,
                idempotencyKey,
                request,
                requestPath,
                () -> createTripWithinRequest(userId, request));
    }

    private ResponseEntity<TripResponse> createTripWithinRequest(long userId, TripCreateRequest request) {
        String name = normalizeName(request.name());
        LocalDate today = lifecycleService.today();
        validateDates(request.startDate(), request.endDate());
        Long regionId = parseRegionId(request.regionId());
        validateRegion(regionId);
        validateBudget(request.budget());

        var now = clock.instant();
        boolean alreadyStarted = !request.startDate().isAfter(today);
        TripRecord created = repository.createTrip(
                userId,
                regionId,
                name,
                request.startDate(),
                request.endDate(),
                request.budget(),
                alreadyStarted ? now : null,
                now);
        return ResponseEntity.created(URI.create("/api/v1/trips/" + created.id()))
                .eTag(etag(created.version()))
                .body(toTripResponse(created, today));
    }

    @Transactional
    public TripPageResponse listTrips(long userId, int page, int size, String status) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.badRequest("INVALID_PAGE", "페이지와 페이지 크기를 확인해 주세요.");
        }
        if (status != null && !List.of("PLANNING", "ONGOING", "COMPLETED").contains(status)) {
            throw ApiException.badRequest("INVALID_TRIP_STATUS", "여행 상태를 확인해 주세요.");
        }
        LocalDate today = lifecycleService.today();
        lifecycleService.reconcileTrips(repository.findUnfrozenStartedTripIds(today, userId));
        long totalItems = repository.countTrips(userId, status, today);
        List<TripResponse> items = repository.listTrips(userId, status, today, page, size).stream()
                .map(trip -> toTripResponse(trip, today))
                .toList();
        int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + size - 1) / size);
        return new TripPageResponse(items, page, size, totalItems, totalPages);
    }

    @Transactional
    public TripResponse getTrip(long userId, long tripId) {
        TripRecord trip = requireTrip(userId, tripId, false, TripPermission.READ);
        lifecycleService.reconcile(trip);
        return toTripResponse(requireTrip(userId, tripId, false, TripPermission.READ), lifecycleService.today());
    }

    @Transactional
    public TripResponse updateTrip(long userId, long tripId, String ifMatch, TripUpdateRequest request) {
        long expectedVersion = parseIfMatch(ifMatch);
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        if (trip.completedAt() != null) {
            throw ApiException.conflict("TRIP_COMPLETED", "완료한 여행은 재개한 뒤 수정할 수 있습니다.");
        }

        boolean hasName = request.name() != null;
        boolean hasRegion = request.regionId() != null;
        boolean hasStartDate = request.startDate() != null;
        boolean hasEndDate = request.endDate() != null;
        if (!hasName && !hasRegion && !hasStartDate && !hasEndDate) {
            throw ApiException.badRequest("EMPTY_TRIP_UPDATE", "수정할 여행 정보를 하나 이상 지정해 주세요.");
        }
        if (request.budget() != null) {
            throw ApiException.badRequest("BUDGET_UPDATE_NOT_SUPPORTED", "여행 예산 변경은 예산 API를 사용해 주세요.");
        }

        if (hasName && !request.name().isString()) {
            throw ApiException.badRequest("INVALID_TRIP_NAME", "여행 이름은 문자열이어야 합니다.");
        }
        String name = hasName ? normalizeName(request.name().asString()) : trip.name();
        Long regionId = hasRegion
                ? (request.regionId().isNull()
                        ? null
                        : request.regionId().isString()
                                ? parseNullableId(request.regionId().asString(), "INVALID_REGION")
                                : throwInvalidRegion())
                : trip.regionId();
        validateRegion(regionId);
        LocalDate startDate = hasStartDate ? patchDate(request.startDate()) : trip.startDate();
        LocalDate endDate = hasEndDate ? patchDate(request.endDate()) : trip.endDate();
        validateDates(startDate, endDate);

        boolean datesChanged = !startDate.equals(trip.startDate()) || !endDate.equals(trip.endDate());
        if (datesChanged && repository.hasVisitOutsideDates(tripId, startDate, endDate)) {
            throw ApiException.conflict(
                    "TRIP_DATES_CONFLICT_WITH_VISITS",
                    "새 여행 일정과 기존 장소 방문일이 충돌합니다.");
        }
        boolean changed = !Objects.equals(name, trip.name())
                || !Objects.equals(regionId, trip.regionId())
                || datesChanged;
        if (changed) {
            int updated = repository.updateTrip(
                    tripId,
                    expectedVersion,
                    name,
                    regionId,
                    startDate,
                    endDate,
                    clock.instant());
            if (updated != 1) {
                throw ApiException.preconditionFailed();
            }
            TripRecord updatedTrip = requireTrip(userId, tripId, true, TripPermission.OWNER);
            lifecycleService.reconcile(updatedTrip);
        }
        return toTripResponse(requireTrip(userId, tripId, false, TripPermission.OWNER), lifecycleService.today());
    }

    /**
     * 여행을 소프트 삭제하고 그 여행의 챗봇 대화는 멤버 것까지 함께 물리 삭제한다(결정 D43, D48).
     * 대기 중인 초대는 취소한다. 멤버에게 알리지 않으며 멤버는 다음 요청에서 404를 받는다.
     */
    @Transactional
    public void deleteTrip(long userId, long tripId, String ifMatch) {
        long expectedVersion = parseIfMatch(ifMatch);
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        if (repository.softDeleteTrip(tripId, expectedVersion, clock.instant()) != 1) {
            throw ApiException.preconditionFailed();
        }
        chatRepository.deleteTripConversations(tripId);
        sharingRepository.cancelPendingInvitations(tripId, clock.instant());
    }

    @Transactional
    public TripResponse completeTrip(long userId, long tripId) {
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        if (trip.completedAt() != null) {
            return toTripResponse(trip, lifecycleService.today());
        }
        if (trip.startDate().isAfter(lifecycleService.today())) {
            throw ApiException.conflict("TRIP_NOT_STARTED", "시작일이 지난 여행만 완료할 수 있습니다.");
        }
        repository.completeTrip(tripId, clock.instant());
        TripRecord completed = requireTrip(userId, tripId, true, TripPermission.OWNER);
        // 최종 리포트는 완료와 같은 트랜잭션에서 저장한다. 재개 뒤 다시 완료하면 새 집계로 바꾼다.
        finalReportService.save(completed, lifecycleService.today());
        return toTripResponse(completed, lifecycleService.today());
    }

    @Transactional
    public TripResponse reopenTrip(long userId, long tripId) {
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.OWNER);
        if (trip.completedAt() != null) {
            repository.reopenTrip(tripId, clock.instant());
            trip = requireTrip(userId, tripId, false, TripPermission.OWNER);
        }
        return toTripResponse(trip, lifecycleService.today());
    }

    @Transactional
    public List<TripPlaceResponse> listTripPlaces(long userId, long tripId) {
        TripRecord trip = requireTrip(userId, tripId, false, TripPermission.READ);
        lifecycleService.reconcile(trip);
        return repository.listTripPlaces(tripId).stream().map(TripService::toTripPlaceResponse).toList();
    }

    public ResponseEntity<?> addTripPlace(
            long userId,
            long tripId,
            String idempotencyKey,
            TripPlaceAddRequest request,
            String requestPath) {
        boolean hasAttraction = request.attractionId() != null
                && !(request.attractionId().isNull() && request.performanceId() != null);
        if (!hasAttraction && request.performanceId() == null) {
            throw ApiException.validation("attractionId", "NOT_NULL", "담을 관광지나 공연을 하나 지정해 주세요.");
        }
        if (hasAttraction && request.performanceId() != null) {
            throw ApiException.validation("performanceId", "ONLY_ONE", "관광지와 공연 중 하나만 담을 수 있습니다.");
        }
        String scope = "trip.place.add:trip:" + tripId;
        return idempotencyStore.execute(
                userId,
                scope,
                idempotencyKey,
                request,
                requestPath,
                () -> addTripPlaceWithinRequest(userId, tripId, request));
    }

    private ResponseEntity<TripPlaceResponse> addTripPlaceWithinRequest(
            long userId,
            long tripId,
            TripPlaceAddRequest request) {
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        requireNotCompleted(trip);
        if (request.performanceId() != null) {
            return addPerformance(userId, trip, parseRequiredNodeId(request.performanceId(), "INVALID_PERFORMANCE_ID"));
        }
        long attractionId = parseRequiredNodeId(request.attractionId(), "INVALID_ATTRACTION_ID");

        var existing = repository.findTripPlaceByAttraction(tripId, attractionId);
        if (existing.isPresent()) {
            return existingPlace(userId, trip, existing.get());
        }

        AttractionSnapshot attraction = repository.lockAttraction(attractionId)
                .orElseThrow(() -> ApiException.notFound());
        if (!attraction.active()) {
            throw ApiException.notFound();
        }
        return createdPlace(userId, trip, repository.createTripPlace(tripId, attraction, clock.instant()));
    }

    /**
     * 공연 담기(결정 D46). 이미 담겨 있으면 공연이 끝났거나 기능이 꺼져 있어도 그대로 준다. 새로 담거나 뺐던 것을
     * 다시 담을 때만 지금 담을 수 있는 공연인지 본다.
     */
    private ResponseEntity<TripPlaceResponse> addPerformance(long userId, TripRecord trip, long performanceId) {
        var existing = repository.findTripPlaceByPerformance(trip.id(), performanceId);
        if (existing.isPresent() && existing.get().removedAt() == null) {
            return existingPlace(userId, trip, existing.get());
        }
        if (!performanceProperties.enabled()) {
            throw ApiException.priceSourceUnavailable();
        }
        PerformanceRecord performance = performanceRepository.lock(performanceId).orElseThrow(ApiException::notFound);
        if (PerformanceService.status(performance, clock) != PerformanceDetailResponse.Status.AVAILABLE) {
            throw ApiException.conflict(
                    "PERFORMANCE_NOT_AVAILABLE", "끝났거나 지금 확인되지 않는 공연은 담을 수 없습니다.");
        }
        return existing.isPresent()
                ? existingPlace(userId, trip, existing.get())
                : createdPlace(userId, trip, repository.createTripPlace(trip.id(), performance, clock.instant()));
    }

    /** 이미 담긴 장소. 뺐던 것이면 되살린다. */
    private ResponseEntity<TripPlaceResponse> existingPlace(long userId, TripRecord trip, TripPlaceRecord place) {
        if (place.removedAt() != null) {
            place = repository.restoreTripPlace(trip.id(), place.id(), clock.instant());
            repository.bumpTripVersion(trip.id(), clock.instant());
            trip = requireTrip(userId, trip.id(), false, TripPermission.EDIT);
        }
        return ResponseEntity.ok()
                .eTag(etag(trip.version()))
                .body(toTripPlaceResponse(place));
    }

    private ResponseEntity<TripPlaceResponse> createdPlace(long userId, TripRecord trip, TripPlaceRecord place) {
        repository.bumpTripVersion(trip.id(), clock.instant());
        return ResponseEntity.status(201)
                .eTag(etag(requireTrip(userId, trip.id(), false, TripPermission.EDIT).version()))
                .body(toTripPlaceResponse(place));
    }

    @Transactional
    public TripPlaceResponse updateTripPlace(
            long userId,
            long tripId,
            long tripPlaceId,
            String ifMatch,
            TripPlaceUpdateRequest request) {
        long expectedVersion = parseIfMatch(ifMatch);
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        if (trip.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        requireNotCompleted(trip);
        TripPlaceRecord place = repository.findTripPlace(tripId, tripPlaceId)
                .filter(row -> row.removedAt() == null)
                .orElseThrow(ApiException::notFound);
        boolean hasVisitedOn = request.visitedOn() != null;
        boolean hasSortOrder = request.sortOrder() != null;
        if (!hasVisitedOn && !hasSortOrder) {
            throw ApiException.badRequest("EMPTY_PLACE_UPDATE", "수정할 장소 정보를 하나 이상 지정해 주세요.");
        }
        LocalDate visitedOn = hasVisitedOn
                ? (request.visitedOn().isNull()
                        ? null
                        : parseDate(request.visitedOn().asString(), "INVALID_VISIT_DATE"))
                : place.visitedOn();
        if (visitedOn != null
                && (visitedOn.isBefore(trip.startDate()) || visitedOn.isAfter(trip.endDate()))) {
            throw ApiException.badRequest("VISIT_DATE_OUTSIDE_TRIP", "방문일은 여행 기간 안에서 지정해 주세요.");
        }
        Integer sortOrder = hasSortOrder ? request.sortOrder() : place.sortOrder();
        if (Objects.equals(visitedOn, place.visitedOn()) && sortOrder == place.sortOrder()) {
            return toTripPlaceResponse(place);
        }
        TripPlaceRecord updated = repository.updateTripPlace(
                tripId,
                tripPlaceId,
                visitedOn,
                sortOrder,
                clock.instant());
        repository.bumpTripVersion(tripId, clock.instant());
        return toTripPlaceResponse(updated);
    }

    @Transactional
    public long removeTripPlace(long userId, long tripId, long tripPlaceId, String ifMatch) {
        long expectedVersion = parseIfMatch(ifMatch);
        TripRecord trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        lifecycleService.reconcile(trip);
        trip = requireTrip(userId, tripId, true, TripPermission.EDIT);
        TripPlaceRecord place = repository.findTripPlace(tripId, tripPlaceId)
                .orElseThrow(ApiException::notFound);
        if (place.removedAt() != null) {
            // 이미 제거된 장소는 재시도로 보고 204를 유지한다(If-Match 형식 검사는 위에서 끝남).
            return trip.version();
        }
        if (expectedVersion != trip.version()) {
            throw ApiException.preconditionFailed();
        }
        requireNotCompleted(trip);
        repository.removeTripPlace(tripId, tripPlaceId, clock.instant());
        repository.bumpTripVersion(tripId, clock.instant());
        return requireTrip(userId, tripId, false, TripPermission.EDIT).version();
    }

    /** 접근 검사는 {@link TripAccess}로 모은다. 멤버 아님·삭제·미존재 여행은 404, 권한이 모자라면 403. */
    private TripRecord requireTrip(long userId, long tripId, boolean lock, TripPermission permission) {
        return lock ? tripAccess.lockOnly(userId, tripId, permission) : tripAccess.require(userId, tripId, permission);
    }

    private void validateRegion(Long regionId) {
        if (regionId != null && !repository.regionExists(regionId)) {
            throw ApiException.badRequest("INVALID_REGION", "존재하는 지역을 선택해 주세요.");
        }
    }

    private static void validateDates(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null || endDate.isBefore(startDate)) {
            throw ApiException.badRequest("INVALID_TRIP_DATES", "여행 시작일과 종료일을 확인해 주세요.");
        }
    }

    private static void validateBudget(Long budget) {
        if (budget != null && (budget < 0 || budget > MAX_SAFE_INTEGER)) {
            throw ApiException.badRequest("INVALID_BUDGET", "예산은 0 이상의 안전한 원 단위 정수여야 합니다.");
        }
    }

    private static String normalizeName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw ApiException.badRequest("INVALID_TRIP_NAME", "여행 이름은 공백이 아닌 1~100자여야 합니다.");
        }
        return name;
    }

    private static Long parseNullableId(String value, String code) {
        if (value == null) {
            return null;
        }
        return parseRequiredId(value, code);
    }

    private static Long parseRegionId(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw ApiException.badRequest("INVALID_REGION", "지역 ID는 10진 문자열 또는 null이어야 합니다.");
        }
        return parseNullableId(value.asString(), "INVALID_REGION");
    }

    private static long parseRequiredNodeId(JsonNode value, String code) {
        if (value == null || !value.isString()) {
            throw ApiException.badRequest(code, "ID는 양의 10진 문자열이어야 합니다.");
        }
        return parseRequiredId(value.asString(), code);
    }

    private static long parseRequiredId(String value, String code) {
        if (value == null || !value.matches("^[0-9]+$")) {
            throw ApiException.badRequest(code, "ID는 양의 10진 문자열이어야 합니다.");
        }
        try {
            long id = Long.parseLong(value);
            if (id < 1) {
                throw ApiException.badRequest(code, "ID는 양의 10진 문자열이어야 합니다.");
            }
            return id;
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest(code, "ID 범위를 확인해 주세요.");
        }
    }

    private static LocalDate parseDate(String value, String code) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            throw ApiException.badRequest(code, "날짜는 YYYY-MM-DD 형식이어야 합니다.");
        }
    }

    private static LocalDate patchDate(JsonNode value) {
        if (!value.isString()) {
            throw ApiException.badRequest("INVALID_TRIP_DATE", "여행 날짜는 YYYY-MM-DD 문자열이어야 합니다.");
        }
        return parseDate(value.asString(), "INVALID_TRIP_DATE");
    }

    private static Long throwInvalidRegion() {
        throw ApiException.badRequest("INVALID_REGION", "지역 ID는 10진 문자열 또는 null이어야 합니다.");
    }

    private static long parseIfMatch(String value) {
        if (value == null || value.isBlank()) {
            throw ApiException.preconditionRequired();
        }
        var matcher = java.util.regex.Pattern.compile(IF_MATCH_PATTERN).matcher(value.trim());
        if (!matcher.matches()) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "If-Match는 따옴표로 감싼 버전이어야 합니다.");
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw ApiException.badRequest("INVALID_IF_MATCH", "If-Match 버전 범위를 확인해 주세요.");
        }
    }

    private static void requireNotCompleted(TripRecord trip) {
        if (trip.completedAt() != null) {
            throw ApiException.conflict("TRIP_COMPLETED", "완료한 여행은 재개한 뒤 수정할 수 있습니다.");
        }
    }

    private static TripResponse toTripResponse(TripRecord trip, LocalDate today) {
        String status = trip.completedAt() != null
                ? "COMPLETED"
                : trip.startDate().isAfter(today) ? "PLANNING" : "ONGOING";
        return new TripResponse(
                Long.toString(trip.id()),
                trip.name(),
                trip.regionId() == null ? null : Long.toString(trip.regionId()),
                trip.startDate(),
                trip.endDate(),
                trip.budget(),
                trip.initialBudget(),
                status,
                trip.completedAt(),
                trip.version());
    }

    private static TripPlaceResponse toTripPlaceResponse(TripPlaceRecord place) {
        return new TripPlaceResponse(
                Long.toString(place.id()),
                place.attractionId() == null ? null : Long.toString(place.attractionId()),
                place.performanceId() == null ? null : Long.toString(place.performanceId()),
                place.name(),
                place.address(),
                place.imageUrl(),
                place.plannedCost(),
                place.visitedOn(),
                place.sortOrder(),
                place.removedAt());
    }

    public static String etag(long version) {
        return "\"" + version + "\"";
    }
}
