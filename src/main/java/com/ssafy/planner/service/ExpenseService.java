package com.ssafy.planner.service;

import com.ssafy.planner.dto.ExpenseCreateRequest;
import com.ssafy.planner.dto.ExpensePageResponse;
import com.ssafy.planner.dto.ExpenseResponse;
import com.ssafy.planner.dto.PersonResponse;
import com.ssafy.planner.dto.ExpenseUpdateRequest;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.model.ExpenseRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ExpenseRepository;
import com.ssafy.planner.repository.ExpenseRepository.ExpenseFilter;
import com.ssafy.planner.repository.TripIdempotencyStore;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class ExpenseService {
    public static final List<String> CATEGORIES =
            List.of("admission", "food", "cafe", "shopping", "transport", "lodging", "etc");
    private static final int MEMO_MAX = 500;
    private static final int KEYWORD_MAX = 100;

    private final ExpenseRepository repository;
    private final TripAccess tripAccess;
    private final TripIdempotencyStore idempotencyStore;
    private final BudgetAlertService budgetAlertService;
    private final TripPeople tripPeople;
    private final Clock clock;

    ExpenseService(
            ExpenseRepository repository,
            TripAccess tripAccess,
            TripIdempotencyStore idempotencyStore,
            BudgetAlertService budgetAlertService,
            TripPeople tripPeople,
            Clock clock) {
        this.repository = repository;
        this.tripAccess = tripAccess;
        this.idempotencyStore = idempotencyStore;
        this.budgetAlertService = budgetAlertService;
        this.tripPeople = tripPeople;
        this.clock = clock;
    }

    @Transactional
    public ExpensePageResponse list(
            long userId,
            long tripId,
            int page,
            int size,
            String from,
            String to,
            String category,
            String keyword) {
        RequestValues.requirePage(page, size);
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        LocalDate fromDate = optionalDateParam("from", from, errors);
        LocalDate toDate = optionalDateParam("to", to, errors);
        if (category != null && !CATEGORIES.contains(category)) {
            errors.add(RequestValues.fieldError("category", "INVALID_CATEGORY", "소비 유형을 확인해 주세요."));
        }
        String trimmedKeyword = keyword == null ? null : keyword.trim();
        if (trimmedKeyword != null && trimmedKeyword.codePointCount(0, trimmedKeyword.length()) > KEYWORD_MAX) {
            errors.add(RequestValues.fieldError("keyword", "SIZE", "검색어는 100자 이하여야 합니다."));
        }
        RequestValues.throwIfInvalid(errors);
        tripAccess.read(userId, tripId, TripPermission.READ);
        ExpenseFilter filter = new ExpenseFilter(
                fromDate,
                toDate,
                category,
                trimmedKeyword == null || trimmedKeyword.isEmpty() ? null : trimmedKeyword);
        long total = repository.count(tripId, filter);
        Map<Long, String> masks = tripPeople.masks(tripId);
        List<ExpenseResponse> items = repository.search(tripId, filter, page, size).stream()
                .map(expense -> toResponse(expense, masks))
                .toList();
        int totalPages = total == 0 ? 0 : (int) ((total + size - 1) / size);
        return new ExpensePageResponse(items, page, size, total, totalPages);
    }

    @Transactional
    public ExpenseResponse get(long userId, long tripId, long expenseId) {
        tripAccess.read(userId, tripId, TripPermission.READ);
        return toResponse(repository.findActive(tripId, expenseId, false).orElseThrow(ApiException::notFound));
    }

    public ResponseEntity<?> create(
            long userId,
            long tripId,
            String idempotencyKey,
            ExpenseCreateRequest request,
            String requestPath) {
        ExpenseInput input = parseCreate(request);
        return idempotencyStore.execute(
                userId,
                "expense.create:trip:" + tripId,
                idempotencyKey,
                request,
                requestPath,
                () -> {
                    TripRecord trip = tripAccess.lockWritable(userId, tripId, TripPermission.EDIT);
                    ExpenseRecord created = insertValidated(trip, userId, input, null);
                    return ResponseEntity.created(URI.create(requestPath + "/" + created.id()))
                            .eTag(RequestValues.etag(created.version()))
                            .body(toResponse(created));
                });
    }

    /**
     * 이미 잠근 쓰기 가능한 여행에 소비를 만든다. 미래 날짜와 장소 소속을 검사한다.
     * 영수증 확정도 같은 규칙으로 소비를 만들고 확인한 상호를 `merchantName`으로 넘긴다(직접 만든 소비는 null).
     * 빈 상호는 null로 저장한다. `recordedBy`는 기록한 사람(영수증 확정이면 확정한 사람, 결정 D48)이다.
     * 커밋되면 예산 알림을 판정한다.
     */
    public ExpenseRecord insertValidated(TripRecord trip, long recordedBy, ExpenseInput input, String merchantName) {
        requireNotFuture(input.spentOn());
        String placeName = activePlaceName(trip.id(), input.tripPlaceId());
        long id = repository.insert(
                trip.id(),
                input.tripPlaceId(),
                placeName,
                merchantName == null || merchantName.isBlank() ? null : merchantName,
                input.category(),
                input.amount(),
                input.spentOn(),
                input.memo(),
                recordedBy,
                clock.instant());
        budgetAlertService.expenseIncreased(trip.id(), input.spentOn());
        return repository.findActive(trip.id(), id, false)
                .orElseThrow(() -> new IllegalStateException("Created expense was not readable."));
    }

    @Transactional
    public ExpenseResponse update(
            long userId,
            long tripId,
            long expenseId,
            String ifMatch,
            ExpenseUpdateRequest request) {
        long expectedVersion = RequestValues.parseIfMatch(ifMatch);
        TripRecord trip = tripAccess.lock(userId, tripId, TripPermission.EDIT);
        ExpenseRecord current = repository.findActive(tripId, expenseId, true).orElseThrow(ApiException::notFound);
        if (current.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        TripAccess.requireNotCompleted(trip);

        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        boolean any = request.tripPlaceId() != null || request.category() != null || request.amount() != null
                || request.spentOn() != null || request.memo() != null;
        if (!any) {
            throw ApiException.validation(List.of(RequestValues.fieldError(
                    "body", "MIN_PROPERTIES", "수정할 소비 정보를 하나 이상 지정해 주세요.")));
        }
        Long tripPlaceId = request.tripPlaceId() == null
                ? current.tripPlaceId()
                : parseTripPlaceId(request.tripPlaceId(), errors);
        String category = request.category() == null ? current.category() : parseCategory(request.category(), errors);
        Long amount = request.amount() == null ? Long.valueOf(current.amount()) : parseAmount(request.amount(), errors);
        LocalDate spentOn = request.spentOn() == null ? current.spentOn() : parseSpentOn(request.spentOn(), errors);
        String memo = request.memo() == null ? current.memo() : parseMemo(request.memo(), errors);
        RequestValues.throwIfInvalid(errors);

        if (request.spentOn() != null) {
            requireNotFuture(spentOn);
        }
        // 장소를 바꿀 때만 새 장소 이름으로 스냅샷을 갱신한다. 그대로면 기존 스냅샷을 유지한다.
        String placeName = Objects.equals(tripPlaceId, current.tripPlaceId())
                ? current.placeName()
                : activePlaceName(tripId, tripPlaceId);
        boolean changed = !Objects.equals(tripPlaceId, current.tripPlaceId())
                || !category.equals(current.category())
                || amount != current.amount()
                || !spentOn.equals(current.spentOn())
                || !memo.equals(current.memo());
        if (!changed) {
            return toResponse(current);
        }
        Instant now = clock.instant();
        if (repository.update(
                tripId, expenseId, expectedVersion, tripPlaceId, placeName, category, amount, spentOn, memo, now)
                != 1) {
            throw ApiException.preconditionFailed();
        }
        // 금액을 줄이거나 메모만 고치면 새로 기준을 넘을 수 없다. 날짜를 오늘로 옮기면 오늘 사용액이 는다.
        if (amount > current.amount() || (!spentOn.equals(current.spentOn()) && spentOn.equals(tripAccess.today()))) {
            budgetAlertService.expenseIncreased(tripId, spentOn);
        }
        return toResponse(repository.findActive(tripId, expenseId, false).orElseThrow());
    }

    @Transactional
    public void delete(long userId, long tripId, long expenseId, String ifMatch) {
        long expectedVersion = RequestValues.parseIfMatch(ifMatch);
        TripRecord trip = tripAccess.lock(userId, tripId, TripPermission.EDIT);
        ExpenseRecord current = repository.findActive(tripId, expenseId, true).orElseThrow(ApiException::notFound);
        if (current.version() != expectedVersion) {
            throw ApiException.preconditionFailed();
        }
        TripAccess.requireNotCompleted(trip);
        if (repository.softDelete(tripId, expenseId, expectedVersion, clock.instant()) != 1) {
            throw ApiException.preconditionFailed();
        }
    }

    /** 생성 요청의 형식 검사. 실패하면 멱등성 키를 예약하기 전에 400을 던진다. */
    static ExpenseInput parseCreate(ExpenseCreateRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        Long tripPlaceId = null;
        if (request.tripPlaceId() == null) {
            errors.add(RequestValues.fieldError(
                    "tripPlaceId", "REQUIRED", "tripPlaceId는 필수입니다. 공통 비용이면 null을 보내 주세요."));
        } else {
            tripPlaceId = parseTripPlaceId(request.tripPlaceId(), errors);
        }
        String category = parseCategory(request.category(), errors);
        Long amount = parseAmount(request.amount(), errors);
        LocalDate spentOn = parseSpentOn(request.spentOn(), errors);
        String memo = request.memo() == null ? "" : parseMemo(request.memo(), errors);
        RequestValues.throwIfInvalid(errors);
        return new ExpenseInput(tripPlaceId, category, amount, spentOn, memo);
    }

    static Long parseTripPlaceId(JsonNode value, List<ProblemResponse.FieldErrorDetail> errors) {
        if (value.isNull()) {
            return null;
        }
        Long id = RequestValues.parseIdOrNull(value);
        if (id == null) {
            errors.add(RequestValues.fieldError("tripPlaceId", "INVALID_ID", "장소 ID는 10진 문자열 또는 null이어야 합니다."));
        }
        return id;
    }

    static String parseCategory(JsonNode value, List<ProblemResponse.FieldErrorDetail> errors) {
        if (value == null || !value.isString() || !CATEGORIES.contains(value.asString())) {
            errors.add(RequestValues.fieldError(
                    "category", value == null ? "REQUIRED" : "INVALID_CATEGORY", "소비 유형을 확인해 주세요."));
            return null;
        }
        return value.asString();
    }

    static Long parseAmount(JsonNode value, List<ProblemResponse.FieldErrorDetail> errors) {
        if (!RequestValues.isAmount(value, 1)) {
            errors.add(RequestValues.fieldError(
                    "amount", value == null ? "REQUIRED" : "INVALID_AMOUNT", "금액은 1 이상의 원 단위 정수여야 합니다."));
            return null;
        }
        return value.asLong();
    }

    static LocalDate parseSpentOn(JsonNode value, List<ProblemResponse.FieldErrorDetail> errors) {
        LocalDate date = RequestValues.parseDateOrNull(value);
        if (date == null) {
            errors.add(RequestValues.fieldError(
                    "spentOn", value == null ? "REQUIRED" : "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다."));
        }
        return date;
    }

    static String parseMemo(JsonNode value, List<ProblemResponse.FieldErrorDetail> errors) {
        if (value.isNull()) {
            return "";
        }
        if (!value.isString()) {
            errors.add(RequestValues.fieldError("memo", "INVALID_TYPE", "메모는 문자열이어야 합니다."));
            return "";
        }
        String memo = value.asString();
        if (memo.codePointCount(0, memo.length()) > MEMO_MAX) {
            errors.add(RequestValues.fieldError("memo", "SIZE", "메모는 500자 이하여야 합니다."));
        }
        return memo;
    }

    private void requireNotFuture(LocalDate spentOn) {
        if (spentOn.isAfter(tripAccess.today())) {
            throw ApiException.badRequest("EXPENSE_DATE_IN_FUTURE", "오늘 이후 날짜의 소비는 기록할 수 없습니다.");
        }
    }

    /** 장소 없는 소비면 null. 이 여행의 제거되지 않은 장소가 아니면 400 `INVALID_TRIP_PLACE`. */
    private String activePlaceName(long tripId, Long tripPlaceId) {
        if (tripPlaceId == null) {
            return null;
        }
        return repository.findActivePlaceName(tripId, tripPlaceId)
                .orElseThrow(() -> ApiException.badRequest(
                        "INVALID_TRIP_PLACE", "이 여행에 저장된 장소를 선택해 주세요."));
    }

    private static LocalDate optionalDateParam(
            String name,
            String value,
            List<ProblemResponse.FieldErrorDetail> errors) {
        if (value == null) {
            return null;
        }
        LocalDate date = RequestValues.parseDateOrNull(value);
        if (date == null) {
            errors.add(RequestValues.fieldError(name, "INVALID_DATE", "날짜는 YYYY-MM-DD 형식이어야 합니다."));
        }
        return date;
    }

    /** 같은 여행 사람들 기준으로 가린 아이디를 만든다({@link TripPeople}). */
    public ExpenseResponse toResponse(ExpenseRecord expense) {
        return toResponse(expense, tripPeople.masks(expense.tripId()));
    }

    static ExpenseResponse toResponse(ExpenseRecord expense, Map<Long, String> masks) {
        return new ExpenseResponse(
                Long.toString(expense.id()),
                Long.toString(expense.tripId()),
                expense.tripPlaceId() == null ? null : Long.toString(expense.tripPlaceId()),
                expense.placeName(),
                expense.merchantName(),
                expense.receiptId() == null ? null : Long.toString(expense.receiptId()),
                expense.category(),
                expense.amount(),
                expense.spentOn(),
                expense.memo(),
                expense.createdAt(),
                expense.updatedAt(),
                expense.version(),
                PersonResponse.recorder(
                        expense.recordedByTracked(),
                        expense.recordedByUserId(),
                        expense.recordedByNickname(),
                        expense.recordedByUserId() == null || expense.recordedByLoginId() == null
                                ? null
                                : TripPeople.maskOf(masks, expense.recordedByUserId(), expense.recordedByLoginId())));
    }

    /** 형식 검사를 통과한 소비 입력값. */
    public record ExpenseInput(Long tripPlaceId, String category, long amount, LocalDate spentOn, String memo) {
    }
}
