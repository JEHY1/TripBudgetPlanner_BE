package com.ssafy.planner.service;

import com.ssafy.planner.dto.PersonResponse;
import com.ssafy.planner.dto.ReceiptConfirmRequest;
import com.ssafy.planner.dto.ReceiptConfirmResponse;
import com.ssafy.planner.dto.ReceiptPageResponse;
import com.ssafy.planner.dto.ReceiptResponse;
import com.ssafy.planner.dto.ReceiptSummaryResponse;
import com.ssafy.planner.exception.ApiException;
import com.ssafy.planner.exception.ProblemResponse;
import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.model.ExpenseRecord;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.model.TripRecord;
import com.ssafy.planner.repository.ExpenseRepository;
import com.ssafy.planner.repository.ReceiptRepository;
import com.ssafy.planner.repository.TripIdempotencyStore;
import com.ssafy.planner.repository.TripSharingRepository;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ReceiptService {
    static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    /** 업로드 검증 때 메모리에 펼치는 최대 픽셀 수. 이보다 큰 이미지는 줄여 읽는다. */
    private static final double DECODE_CHECK_PIXELS = 2_000_000;
    private static final Object DECODE_LOCK = new Object();
    static final int POLL_AFTER_SECONDS = 2;
    static final Duration UNCONFIRMED_RETENTION = Duration.ofDays(7);
    static final Duration CONFIRMED_IMAGE_RETENTION = Duration.ofDays(30);
    private static final Map<String, String> EXTENSIONS = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp");
    static final List<String> STATUSES = List.of(
            "UPLOADED", "PROCESSING", "REVIEW_REQUIRED", "CONFIRMED", "FAILED", "CANCELLED", "EXPIRED");
    private static final List<String> OPEN_STATES = List.of("UPLOADED", "PROCESSING", "REVIEW_REQUIRED", "FAILED");

    private final ReceiptRepository repository;
    private final ExpenseRepository expenseRepository;
    private final ExpenseService expenseService;
    private final ReceiptImageStorage storage;
    private final ReceiptOcrProcessor ocrProcessor;
    private final TripAccess tripAccess;
    private final TripIdempotencyStore idempotencyStore;
    private final TripSharingRepository sharingRepository;
    private final TripPeople tripPeople;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    ReceiptService(
            ReceiptRepository repository,
            ExpenseRepository expenseRepository,
            ExpenseService expenseService,
            ReceiptImageStorage storage,
            ReceiptOcrProcessor ocrProcessor,
            TripAccess tripAccess,
            TripIdempotencyStore idempotencyStore,
            TripSharingRepository sharingRepository,
            TripPeople tripPeople,
            ObjectMapper objectMapper,
            Clock clock) {
        this.repository = repository;
        this.expenseRepository = expenseRepository;
        this.expenseService = expenseService;
        this.storage = storage;
        this.ocrProcessor = ocrProcessor;
        this.tripAccess = tripAccess;
        this.idempotencyStore = idempotencyStore;
        this.sharingRepository = sharingRepository;
        this.tripPeople = tripPeople;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public ResponseEntity<?> upload(
            long userId,
            long tripId,
            String idempotencyKey,
            MultipartFile file,
            String requestPath) {
        UploadedImage image = validateImage(file);
        // 멱등성 fingerprint는 파일 SHA-256과 메타데이터로 만든다(원본 바이트는 저장하지 않음).
        UploadFingerprint fingerprint =
                new UploadFingerprint(HexFormat.of().formatHex(image.sha256()), image.mimeType(), image.bytes().length);
        return idempotencyStore.execute(
                userId,
                "receipt.upload:trip:" + tripId,
                idempotencyKey,
                fingerprint,
                requestPath,
                () -> {
                    tripAccess.lockWritable(userId, tripId, TripPermission.EDIT);
                    // 객체 키에는 사용자·여행 식별자를 넣지 않는다(소유 관계는 DB가 관리).
                    String storageKey = "receipts/" + UUID.randomUUID() + "." + EXTENSIONS.get(image.mimeType());
                    storage.store(storageKey, image.bytes());
                    deleteImageOnRollback(storageKey);
                    Instant now = clock.instant();
                    long receiptId = repository.insert(
                            userId,
                            tripId,
                            storageKey,
                            image.mimeType(),
                            image.bytes().length,
                            image.sha256(),
                            now,
                            now.plus(UNCONFIRMED_RETENTION));
                    ocrProcessor.startAfterCommit(receiptId);
                    ReceiptRecord receipt = repository.find(tripId, receiptId, false).orElseThrow();
                    return ResponseEntity.status(HttpStatus.ACCEPTED)
                            .location(URI.create(requestPath + "/" + receiptId))
                            .header(HttpHeaders.RETRY_AFTER, Integer.toString(POLL_AFTER_SECONDS))
                            .body(toSummary(receipt));
                });
    }

    /** 소유자의 영수증 목록(`uploadedAt DESC, id DESC`, opaque cursor). 알림 목록과 같은 cursor/limit 규약. */
    @Transactional
    public ReceiptPageResponse list(long userId, long tripId, List<String> statuses, String cursor, int limit) {
        TimeIdCursor.requireLimit(limit);
        List<String> statusFilter = statuses == null ? List.of() : statuses.stream().distinct().toList();
        for (String status : statusFilter) {
            if (!STATUSES.contains(status)) {
                throw ApiException.validation(List.of(RequestValues.fieldError(
                        "status", "INVALID_STATUS", "영수증 상태를 확인해 주세요.")));
            }
        }
        TimeIdCursor after = TimeIdCursor.decodeOrNull(cursor);
        TripRecord trip = tripAccess.read(userId, tripId, TripPermission.READ);
        List<ReceiptRecord> rows = repository.list(
                tripId,
                statusFilter,
                after == null ? null : after.at(),
                after == null ? null : after.id(),
                limit + 1);
        boolean hasMore = rows.size() > limit;
        List<ReceiptRecord> page = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = null;
        if (hasMore) {
            ReceiptRecord last = page.get(page.size() - 1);
            nextCursor = new TimeIdCursor(last.uploadedAt(), last.id()).encode();
        }
        return new ReceiptPageResponse(toResponses(page, userId, trip), nextCursor);
    }

    @Transactional
    public ReceiptResponse get(long userId, long tripId, long receiptId) {
        TripRecord trip = tripAccess.read(userId, tripId, TripPermission.READ);
        return toResponse(requireReceipt(tripId, receiptId, false), userId, trip);
    }

    @Transactional
    public void cancel(long userId, long tripId, long receiptId) {
        TripRecord trip = tripAccess.lock(userId, tripId, TripPermission.EDIT);
        ReceiptRecord receipt = requireReceipt(tripId, receiptId, true);
        // 취소는 사진을 지우므로 사진 삭제와 같이 올린 사람과 여행을 만든 사람만 한다(결정 D48).
        TripAccess.requireOwnerOrCreator(trip, userId, receipt.userId());
        if ("CONFIRMED".equals(receipt.status())) {
            throw ApiException.receiptAlreadyConfirmed(Long.toString(receipt.expenseId()));
        }
        if (!OPEN_STATES.contains(receipt.status())) {
            return;
        }
        storage.delete(receipt.storageKey());
        repository.closeUnconfirmed(receiptId, "CANCELLED", clock.instant());
    }

    public ResponseEntity<?> retry(long userId, long tripId, long receiptId, String idempotencyKey, String requestPath) {
        return idempotencyStore.execute(
                userId,
                "receipt.ocr.retry:trip:" + tripId + ":receipt:" + receiptId,
                idempotencyKey,
                Map.of("receiptId", Long.toString(receiptId)),
                requestPath,
                () -> {
                    tripAccess.lock(userId, tripId, TripPermission.EDIT);
                    ReceiptRecord receipt = requireReceipt(tripId, receiptId, true);
                    if (!"FAILED".equals(receipt.status())
                            || !repository.transition(receiptId, "FAILED", "PROCESSING")) {
                        throw ApiException.conflict("RECEIPT_NOT_RETRYABLE", "OCR에 실패한 영수증만 다시 시도할 수 있습니다.");
                    }
                    ocrProcessor.startAfterCommit(receiptId);
                    return ResponseEntity.status(HttpStatus.ACCEPTED)
                            .body(toSummary(repository.find(tripId, receiptId, false).orElseThrow()));
                });
    }

    public ResponseEntity<?> confirm(
            long userId,
            long tripId,
            long receiptId,
            String idempotencyKey,
            ReceiptConfirmRequest request,
            String requestPath) {
        ConfirmInput input = parseConfirm(request);
        return idempotencyStore.execute(
                userId,
                "receipt.confirm:trip:" + tripId + ":receipt:" + receiptId,
                idempotencyKey,
                request,
                requestPath,
                () -> {
                    TripRecord trip = tripAccess.lock(userId, tripId, TripPermission.EDIT);
                    ReceiptRecord receipt = requireReceipt(tripId, receiptId, true);
                    if ("CONFIRMED".equals(receipt.status())) {
                        throw ApiException.receiptAlreadyConfirmed(Long.toString(receipt.expenseId()));
                    }
                    TripAccess.requireNotCompleted(trip);
                    if (!"REVIEW_REQUIRED".equals(receipt.status())) {
                        throw ApiException.conflict("RECEIPT_NOT_READY", "검토할 수 있는 상태의 영수증이 아닙니다.");
                    }
                    String merchantName = input.merchantNameProvided() ? input.merchantName() : receipt.merchantName();
                    ExpenseRecord created = expenseService.insertValidated(trip, userId, input.expense(), merchantName);
                    Instant now = clock.instant();
                    repository.confirm(
                            receiptId,
                            created.id(),
                            merchantName,
                            now,
                            now.plus(CONFIRMED_IMAGE_RETENTION));
                    ExpenseRecord linked = expenseRepository.findActive(tripId, created.id(), false).orElseThrow();
                    ReceiptRecord confirmed = repository.find(tripId, receiptId, false).orElseThrow();
                    return ResponseEntity.status(HttpStatus.CREATED)
                            .body(new ReceiptConfirmResponse(
                                    toResponse(confirmed, userId, trip), expenseService.toResponse(linked)));
                });
    }

    @Transactional
    public ReceiptImage image(long userId, long tripId, long receiptId) {
        tripAccess.read(userId, tripId, TripPermission.READ);
        ReceiptRecord receipt = requireReceipt(tripId, receiptId, false);
        boolean expired = receipt.imageDeletedAt() != null
                || (receipt.imageExpiresAt() != null && !receipt.imageExpiresAt().isAfter(clock.instant()));
        byte[] bytes = expired ? null : storage.read(receipt.storageKey()).orElse(null);
        if (bytes == null) {
            throw ApiException.gone("RECEIPT_IMAGE_EXPIRED", "영수증 이미지가 삭제되었거나 보존 기간이 지났습니다.");
        }
        return new ReceiptImage(receipt.mimeType(), bytes);
    }

    @Transactional
    public void deleteImage(long userId, long tripId, long receiptId) {
        TripRecord trip = tripAccess.lock(userId, tripId, TripPermission.EDIT);
        ReceiptRecord receipt = requireReceipt(tripId, receiptId, true);
        TripAccess.requireOwnerOrCreator(trip, userId, receipt.userId());
        if (receipt.imageDeletedAt() != null) {
            return;
        }
        storage.delete(receipt.storageKey());
        repository.markImageDeleted(receiptId, clock.instant());
    }

    private ReceiptRecord requireReceipt(long tripId, long receiptId, boolean lock) {
        return repository.find(tripId, receiptId, lock).orElseThrow(ApiException::notFound);
    }

    private void deleteImageOnRollback(String storageKey) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        storage.delete(storageKey);
                    }
                }
            });
        }
    }

    /** 용량(413), 선언 형식(415), 시그니처(400 INVALID_IMAGE), 화소 수(413), 디코딩(400 INVALID_IMAGE) 순서로 검사한다. */
    static UploadedImage validateImage(MultipartFile file) {
        if (file == null) {
            throw ApiException.validation(List.of(RequestValues.fieldError("file", "REQUIRED", "영수증 파일이 필요합니다.")));
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw ApiException.fileTooLarge();
        }
        String declared = file.getContentType() == null
                ? ""
                : file.getContentType().split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
        if (!EXTENSIONS.containsKey(declared)) {
            throw ApiException.unsupportedMediaType();
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException exception) {
            throw ApiException.badRequest("INVALID_IMAGE", "이미지를 읽을 수 없습니다.");
        }
        if (!declared.equals(detectMimeType(bytes))) {
            throw invalidImage();
        }
        boolean tooLarge;
        try {
            tooLarge = ReceiptImageSize.tooLarge(declared, bytes);
        } catch (IOException exception) {
            throw invalidImage();
        }
        if (tooLarge) {
            throw ApiException.imageDimensionsTooLarge();
        }
        if (!decodable(declared, bytes)) {
            throw invalidImage();
        }
        return new UploadedImage(bytes, declared, sha256(bytes));
    }

    private static ApiException invalidImage() {
        return ApiException.badRequest("INVALID_IMAGE", "이미지 형식이 올바르지 않습니다.");
    }

    static String detectMimeType(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        if (bytes.length >= png.length && java.util.Arrays.equals(bytes, 0, png.length, png, 0, png.length)) {
            return "image/png";
        }
        if (bytes.length >= 12
                && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    /** JPEG·PNG는 JDK 디코더로 확인한다. WebP는 JDK 디코더가 없어 시그니처와 크기까지만 확인한다. */
    static boolean decodable(String mimeType, byte[] bytes) {
        if ("image/webp".equals(mimeType)) {
            return true;
        }
        // 파일은 10MB 이하여도 펼치면 수백 MB가 될 수 있다. 한 번에 한 장만, 줄을 건너뛰며 읽어 작은 서버에서도 메모리를 지킨다.
        synchronized (DECODE_LOCK) {
            ImageReader reader = null;
            try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) {
                    return false;
                }
                reader = readers.next();
                reader.setInput(input, true, true);
                double pixels = (double) reader.getWidth(0) * reader.getHeight(0);
                int step = Math.max(1, (int) Math.ceil(Math.sqrt(pixels / DECODE_CHECK_PIXELS)));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param) != null;
            } catch (IOException | RuntimeException exception) {
                return false;
            } finally {
                if (reader != null) {
                    reader.dispose();
                }
            }
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static ConfirmInput parseConfirm(ReceiptConfirmRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = new ArrayList<>();
        Long tripPlaceId = null;
        if (request.tripPlaceId() == null) {
            errors.add(RequestValues.fieldError(
                    "tripPlaceId", "REQUIRED", "tripPlaceId는 필수입니다. 공통 비용이면 null을 보내 주세요."));
        } else {
            tripPlaceId = ExpenseService.parseTripPlaceId(request.tripPlaceId(), errors);
        }
        String category = ExpenseService.parseCategory(request.category(), errors);
        Long amount = ExpenseService.parseAmount(request.amount(), errors);
        var spentOn = ExpenseService.parseSpentOn(request.spentOn(), errors);
        String memo = request.memo() == null ? "" : ExpenseService.parseMemo(request.memo(), errors);
        JsonNode merchant = request.merchantName();
        String merchantName = null;
        if (merchant != null && !merchant.isNull()) {
            if (!merchant.isString() || merchant.asString().codePointCount(0, merchant.asString().length()) > 200) {
                errors.add(RequestValues.fieldError("merchantName", "INVALID", "상호명은 200자 이하 문자열이어야 합니다."));
            } else {
                merchantName = merchant.asString();
            }
        }
        RequestValues.throwIfInvalid(errors);
        return new ConfirmInput(
                new ExpenseService.ExpenseInput(tripPlaceId, category, amount, spentOn, memo),
                merchant != null,
                merchantName);
    }

    private static ReceiptSummaryResponse toSummary(ReceiptRecord receipt) {
        return new ReceiptSummaryResponse(
                Long.toString(receipt.id()),
                Long.toString(receipt.tripId()),
                receipt.status(),
                receipt.uploadedAt(),
                POLL_AFTER_SECONDS);
    }

    private ReceiptResponse toResponse(ReceiptRecord receipt, long viewerId, TripRecord trip) {
        return toResponses(List.of(receipt), viewerId, trip).get(0);
    }

    /** 올린 사람은 같은 여행 멤버에게만 보인다. 탈퇴하면 영수증 행도 지우므로 올린 사람은 늘 있다(결정 D48). */
    private List<ReceiptResponse> toResponses(List<ReceiptRecord> receipts, long viewerId, TripRecord trip) {
        Map<Long, TripSharingRepository.Profile> profiles =
                sharingRepository.profiles(receipts.stream().map(ReceiptRecord::userId).distinct().toList());
        Map<Long, String> masks = receipts.isEmpty() ? Map.of() : tripPeople.masks(trip.id());
        return receipts.stream().map(receipt -> {
            TripSharingRepository.Profile profile = profiles.get(receipt.userId());
            PersonResponse uploadedBy = profile == null
                    ? PersonResponse.WITHDRAWN_USER
                    : PersonResponse.user(receipt.userId(), profile.nickname(),
                            TripPeople.maskOf(masks, receipt.userId(), profile.loginId()));
            return toResponse(receipt, uploadedBy,
                    TripAccess.isOwner(trip, viewerId) || receipt.userId() == viewerId);
        }).toList();
    }

    private ReceiptResponse toResponse(ReceiptRecord receipt, PersonResponse uploadedBy, boolean canDelete) {
        return new ReceiptResponse(
                Long.toString(receipt.id()),
                Long.toString(receipt.tripId()),
                receipt.expenseId() == null ? null : Long.toString(receipt.expenseId()),
                receipt.status(),
                receipt.uploadedAt(),
                receipt.processedAt(),
                receipt.confirmedAt(),
                receipt.imageExpiresAt(),
                receipt.imageDeletedAt(),
                receipt.merchantName(),
                receipt.transactionDate(),
                receipt.currency(),
                receipt.totalAmount(),
                receipt.ocrErrorCode(),
                confidence(receipt.confidencePayload()),
                repository.hasDuplicateCandidate(receipt),
                uploadedBy,
                canDelete);
    }

    private Map<String, Double> confidence(String payload) {
        if (payload == null) {
            return null;
        }
        try {
            return objectMapper.readValue(payload, new TypeReference<Map<String, Double>>() { });
        } catch (JacksonException exception) {
            return null;
        }
    }

    record UploadedImage(byte[] bytes, String mimeType, byte[] sha256) {
    }

    record UploadFingerprint(String sha256, String mimeType, long size) {
    }

    record ConfirmInput(ExpenseService.ExpenseInput expense, boolean merchantNameProvided, String merchantName) {
    }

    public record ReceiptImage(String mimeType, byte[] bytes) {
    }
}
