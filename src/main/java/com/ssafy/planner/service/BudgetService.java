package com.ssafy.planner.service;

import com.ssafy.planner.dto.BudgetSummaryResponse;
import com.ssafy.planner.dto.BudgetUpdateRequest;
import com.ssafy.planner.dto.PlaceBudgetUpdateRequest;
import com.ssafy.planner.dto.TransportAdditionRequest;
import com.ssafy.planner.dto.TransportAdditionResponse;
import com.ssafy.planner.dto.TripPlaceResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.model.CommonBudgetRecord;
import com.ssafy.planner.model.PlaceBudgetRecord;
import com.ssafy.planner.model.TripPlaceRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.BudgetRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class BudgetService {
    private static final String TRANSPORT = "transport";

    private final BudgetRepository budgetRepository;
    private final TripRepository tripRepository;
    private final TripAccess tripAccess;
    private final BudgetAlertService budgetAlertService;
    private final TripIdempotencyStore idempotencyStore;
    private final Clock clock;

    BudgetService(
            BudgetRepository budgetRepository,
            TripRepository tripRepository,
            TripAccess tripAccess,
            BudgetAlertService budgetAlertService,
            TripIdempotencyStore idempotencyStore,
            Clock clock) {
        this.budgetRepository = budgetRepository;
        this.tripRepository = tripRepository;
        this.tripAccess = tripAccess;
        this.budgetAlertService = budgetAlertService;
        this.idempotencyStore = idempotencyStore;
        this.clock = clock;
    }

    @Transactional
    public BudgetSummaryResponse getBudget(long userId, long tripId) {
        TripRecord trip = tripAccess.read(userId, tripId, TripPermission.READ);
        return summarize(trip);
    }

    @Transactional
    public BudgetSummaryResponse replaceBudget(
            long userId,
            long tripId,
            String ifMatch,
            BudgetUpdateRequest request) {
        TripRecord trip = tripAccess.lockVersioned(userId, tripId, ifMatch, TripPermission.EDIT);
        Long budget = parseBudget(request.budget());
        Map<String, Long> commonCosts = parseCommonCosts(request.commonCosts());

        Map<String, CommonBudgetRecord> current = budgetRepository.findCommonBudgets(tripId);
        boolean budgetChanged = !Objects.equals(budget, trip.budget());
        boolean initialWillBeFixed = trip.initialBudget() == null && budget != null;
        Instant now = clock.instant();
        boolean changed = budgetChanged || initialWillBeFixed;
        if (budgetChanged || initialWillBeFixed) {
            budgetRepository.updateBudget(tripId, budget, budgetChanged, now);
        }
        for (Map.Entry<String, Long> entry : commonCosts.entrySet()) {
            CommonBudgetRecord row = current.get(entry.getKey());
            Long previous = row == null ? null : row.plannedCost();
            if (row == null || !Objects.equals(previous, entry.getValue())) {
                budgetRepository.upsertCommonBudget(tripId, entry.getKey(), entry.getValue(), now);
                changed = true;
            }
        }
        if (changed) {
            tripRepository.bumpTripVersion(tripId, now);
        }
        if (budgetChanged) {
            budgetAlertService.budgetChanged(tripId);
        }
        return summarize(tripAccess.reload(userId, tripId, TripPermission.READ));
    }

    /** 장소 예상 비용을 대입하고 바뀐 장소와 새 trip version을 돌려준다. */
    @Transactional
    public PlaceBudgetResult replacePlaceBudget(
            long userId,
            long tripId,
            long tripPlaceId,
            String ifMatch,
            PlaceBudgetUpdateRequest request) {
        TripRecord trip = tripAccess.lockVersioned(userId, tripId, ifMatch, TripPermission.EDIT);
        TripPlaceRecord place = tripRepository.findTripPlace(tripId, tripPlaceId)
                .filter(row -> row.removedAt() == null)
                .orElseThrow(ApiException::notFound);
        JsonNode value = request.plannedCost();
        if (value == null || (!value.isNull() && !RequestValues.isAmount(value, 0))) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "plannedCost",
                    value == null ? "REQUIRED" : "INVALID_AMOUNT",
                    "예상 비용은 0 이상의 원 단위 정수 또는 null이어야 합니다.")));
        }
        Long plannedCost = value.isNull() ? null : value.asLong();
        if (Objects.equals(plannedCost, place.plannedCost())) {
            return new PlaceBudgetResult(toPlaceResponse(place), trip.version());
        }
        Instant now = clock.instant();
        budgetRepository.updatePlacePlannedCost(tripId, tripPlaceId, plannedCost, now);
        tripRepository.bumpTripVersion(tripId, now);
        TripPlaceRecord updated = tripRepository.findTripPlace(tripId, tripPlaceId).orElseThrow();
        return new PlaceBudgetResult(toPlaceResponse(updated), tripAccess.reload(userId, tripId, TripPermission.READ).version());
    }

    /**
     * 확인한 교통비를 지금의 교통 예상 비용에 더한다(결정 D44, D45). 미정이면 0에 더한다.
     *
     * <p>요청 값과 If-Match 형식은 멱등 키를 쓰기 전에 본다. 지문에 If-Match를 넣지 않아, 응답을 못 받은 뒤 버전이
     * 바뀌어도 같은 키로 첫 결과를 받는다. 다른 키로 두 번 보내면 두 번째는 버전이 달라 412다.
     */
    public ResponseEntity<?> addTransport(
            long userId,
            long tripId,
            String idempotencyKey,
            String ifMatch,
            TransportAdditionRequest request,
            String requestPath) {
        List<TransportAdditionResponse.Item> items = parseTransportItems(request);
        RequestValues.parseIfMatch(ifMatch);
        return idempotencyStore.execute(
                userId,
                "budget.transport.add:trip:" + tripId,
                idempotencyKey,
                items,
                requestPath,
                () -> addTransportWithinRequest(userId, tripId, ifMatch, items));
    }

    private ResponseEntity<TransportAdditionResponse> addTransportWithinRequest(
            long userId, long tripId, String ifMatch, List<TransportAdditionResponse.Item> items) {
        tripAccess.lockVersioned(userId, tripId, ifMatch, TripPermission.EDIT);
        CommonBudgetRecord current = budgetRepository.findCommonBudgets(tripId).get(TRANSPORT);
        long before = current == null || current.plannedCost() == null ? 0 : current.plannedCost();
        long added = 0;
        for (TransportAdditionResponse.Item item : items) {
            if (item.amount() > RequestValues.MAX_SAFE_INTEGER - before - added) {
                throw ApiException.validation("items", "INVALID_AMOUNT", "더한 교통비가 너무 큽니다.");
            }
            added += item.amount();
        }
        Instant now = clock.instant();
        budgetRepository.upsertCommonBudget(tripId, TRANSPORT, before + added, now);
        tripRepository.bumpTripVersion(tripId, now);
        BudgetSummaryResponse budget = summarize(tripAccess.reload(userId, tripId, TripPermission.READ));
        return ResponseEntity.ok()
                .eTag(RequestValues.etag(budget.version()))
                .body(new TransportAdditionResponse(added, items, budget));
    }

    /** 기준 운임을 조회하지 않는 수단(국내선)은 직접 넣은 금액만 받는다. */
    private static List<TransportAdditionResponse.Item> parseTransportItems(TransportAdditionRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        List<TransportAdditionResponse.Item> items = new ArrayList<>();
        for (int i = 0; i < request.items().size(); i++) {
            TransportAdditionRequest.Item item = request.items().get(i);
            String field = "items[" + i + "].";
            if (item.source() == TransportAdditionRequest.Source.STANDARD_FARE && !item.mode().comparable()) {
                errors.add(RequestValues.fieldError(
                        field + "source", "NOT_ALLOWED", "이 교통수단은 직접 넣은 금액만 더할 수 있습니다."));
            }
            if (RequestValues.isAmount(item.amount(), 1)) {
                items.add(new TransportAdditionResponse.Item(item.mode(), item.source(), item.amount().asLong()));
            } else {
                errors.add(RequestValues.fieldError(
                        field + "amount", "INVALID_AMOUNT", "금액은 1 이상의 원 단위 정수여야 합니다."));
            }
        }
        RequestValues.throwIfInvalid(errors);
        return items;
    }

    private BudgetSummaryResponse summarize(TripRecord trip) {
        long tripId = trip.id();
        List<PlaceBudgetRecord> places = budgetRepository.listPlaceBudgets(tripId);
        Map<String, CommonBudgetRecord> common = budgetRepository.findCommonBudgets(tripId);
        Map<String, Long> commonSpent = budgetRepository.sumCommonSpent(tripId);
        long spent = budgetRepository.sumSpent(tripId);

        long allocated = 0;
        List<BudgetSummaryResponse.PlaceBudgetRow> placeRows = new ArrayList<>();
        for (PlaceBudgetRecord place : places) {
            allocated += place.plannedCost() == null ? 0 : place.plannedCost();
            placeRows.add(new BudgetSummaryResponse.PlaceBudgetRow(
                    Long.toString(place.tripPlaceId()),
                    place.name(),
                    place.plannedCost(),
                    place.initialPlannedCost(),
                    place.includedInInitialPlan(),
                    place.spent()));
        }
        List<BudgetSummaryResponse.CommonCostRow> commonRows = new ArrayList<>();
        for (String type : BudgetMath.COMMON_COST_TYPES) {
            CommonBudgetRecord row = common.get(type);
            Long planned = row == null ? null : row.plannedCost();
            allocated += planned == null ? 0 : planned;
            commonRows.add(new BudgetSummaryResponse.CommonCostRow(
                    type,
                    planned,
                    row == null ? null : row.initialPlannedCost(),
                    commonSpent.getOrDefault(type, 0L)));
        }
        Long initialAllocated = trip.initialPlanFrozenAt() == null
                ? null
                : budgetRepository.sumInitialAllocated(tripId, trip.initialPlanFrozenAt());
        return new BudgetSummaryResponse(
                trip.budget(),
                trip.initialBudget(),
                spent,
                BudgetMath.remaining(trip.budget(), spent),
                BudgetMath.spentRate(trip.budget(), spent),
                allocated,
                trip.budget() == null ? null : trip.budget() - allocated,
                initialAllocated,
                trip.initialPlanFrozenAt(),
                placeRows,
                commonRows,
                trip.version());
    }

    private static Long parseBudget(JsonNode value) {
        if (value == null) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "budget", "REQUIRED", "budget은 필수입니다. 미정이면 null을 보내 주세요.")));
        }
        if (value.isNull()) {
            return null;
        }
        if (!RequestValues.isAmount(value, 0)) {
            throw ApiException.badRequest("INVALID_BUDGET", "예산은 0 이상의 안전한 원 단위 정수여야 합니다.");
        }
        return value.asLong();
    }

    private static Map<String, Long> parseCommonCosts(JsonNode value) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        if (value == null || !value.isObject()) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "commonCosts", value == null ? "REQUIRED" : "INVALID_TYPE",
                    "commonCosts는 transport, lodging, etc를 가진 객체여야 합니다.")));
        }
        for (String name : value.propertyNames()) {
            if (!BudgetMath.COMMON_COST_TYPES.contains(name)) {
                errors.add(RequestValues.fieldError(
                        "commonCosts." + name, "UNKNOWN_PROPERTY", "알 수 없는 공통 비용 유형입니다."));
            }
        }
        Map<String, Long> result = new LinkedHashMap<>();
        for (String type : BudgetMath.COMMON_COST_TYPES) {
            JsonNode cost = value.get(type);
            if (cost == null) {
                errors.add(RequestValues.fieldError("commonCosts." + type, "REQUIRED", "값이 필요합니다(미정이면 null)."));
            } else if (cost.isNull()) {
                result.put(type, null);
            } else if (RequestValues.isAmount(cost, 0)) {
                result.put(type, cost.asLong());
            } else {
                errors.add(RequestValues.fieldError(
                        "commonCosts." + type, "INVALID_AMOUNT", "0 이상의 원 단위 정수 또는 null이어야 합니다."));
            }
        }
        RequestValues.throwIfInvalid(errors);
        return result;
    }

    private static TripPlaceResponse toPlaceResponse(TripPlaceRecord place) {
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

    public record PlaceBudgetResult(TripPlaceResponse place, long tripVersion) {
    }
}
