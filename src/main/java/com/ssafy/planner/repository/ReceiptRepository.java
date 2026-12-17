package com.ssafy.planner.repository;

import com.ssafy.planner.model.ReceiptRecord;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 영수증 상태와 OCR 후보값. 상태 전이는 현재 상태 조건부 UPDATE로 한 번만 일어나게 한다. */
@Repository
public class ReceiptRepository {
    private static final String COLUMNS =
            "id, user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status, merchant_name, "
                    + "transaction_date, currency, total_amount, confidence_payload, ocr_error_code, expense_id, "
                    + "uploaded_at, processed_at, confirmed_at, image_expires_at, image_deleted_at";

    private static final RowMapper<ReceiptRecord> MAPPER = (rs, row) -> new ReceiptRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getLong("trip_id"),
            rs.getString("storage_key"),
            rs.getString("mime_type"),
            rs.getLong("file_size"),
            rs.getBytes("content_sha256"),
            rs.getString("status"),
            rs.getString("merchant_name"),
            rs.getObject("transaction_date", LocalDate.class),
            rs.getString("currency"),
            nullableLong(rs, "total_amount"),
            rs.getString("confidence_payload"),
            rs.getString("ocr_error_code"),
            nullableLong(rs, "expense_id"),
            instant(rs, "uploaded_at"),
            instant(rs, "processed_at"),
            instant(rs, "confirmed_at"),
            instant(rs, "image_expires_at"),
            instant(rs, "image_deleted_at"));

    private final JdbcTemplate jdbcTemplate;

    ReceiptRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<ReceiptRecord> find(long tripId, long receiptId, boolean lock) {
        return jdbcTemplate.query(
                        "SELECT " + COLUMNS + " FROM receipts WHERE trip_id = ? AND id = ? AND deleted_at IS NULL"
                                + (lock ? " FOR UPDATE" : ""),
                        MAPPER,
                        tripId,
                        receiptId)
                .stream()
                .findFirst();
    }

    /**
     * 여행의 삭제되지 않은 영수증을 `uploadedAt DESC, id DESC`로 돌려준다.
     * `statuses`가 비어 있으면 상태 조건 없음. `afterUploadedAt`/`afterId`가 있으면 그 항목 다음부터.
     */
    public List<ReceiptRecord> list(
            long tripId, List<String> statuses, Instant afterUploadedAt, Long afterId, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT " + COLUMNS + " FROM receipts WHERE trip_id = ? AND deleted_at IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(tripId);
        if (!statuses.isEmpty()) {
            sql.append(" AND status IN (").append(String.join(", ", java.util.Collections.nCopies(statuses.size(), "?")))
                    .append(")");
            args.addAll(statuses);
        }
        if (afterUploadedAt != null && afterId != null) {
            sql.append(" AND (uploaded_at < ? OR (uploaded_at = ? AND id < ?))");
            Timestamp uploadedAt = Timestamp.from(afterUploadedAt);
            args.add(uploadedAt);
            args.add(uploadedAt);
            args.add(afterId);
        }
        sql.append(" ORDER BY uploaded_at DESC, id DESC LIMIT ?");
        args.add(limit);
        return jdbcTemplate.query(sql.toString(), MAPPER, args.toArray());
    }

    public Optional<ReceiptRecord> findById(long receiptId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM receipts WHERE id = ?", MAPPER, receiptId)
                .stream()
                .findFirst();
    }

    public long insert(
            long userId,
            long tripId,
            String storageKey,
            String mimeType,
            long fileSize,
            byte[] sha256,
            Instant uploadedAt,
            Instant imageExpiresAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO receipts
                        (user_id, trip_id, storage_key, mime_type, file_size, content_sha256, status,
                         uploaded_at, image_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'UPLOADED', ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            statement.setLong(2, tripId);
            statement.setString(3, storageKey);
            statement.setString(4, mimeType);
            statement.setLong(5, fileSize);
            statement.setBytes(6, sha256);
            statement.setTimestamp(7, Timestamp.from(uploadedAt));
            statement.setTimestamp(8, Timestamp.from(imageExpiresAt));
            return statement;
        }, keyHolder);
        return Optional.ofNullable(keyHolder.getKey())
                .orElseThrow(() -> new IllegalStateException("Receipt insert returned no id."))
                .longValue();
    }

    /** `from` 상태일 때만 `to`로 바꾼다. 바뀌었으면 true. */
    public boolean transition(long receiptId, String from, String to) {
        return jdbcTemplate.update(
                "UPDATE receipts SET status = ? WHERE id = ? AND status = ? AND deleted_at IS NULL",
                to,
                receiptId,
                from) == 1;
    }

    /** PROCESSING 상태일 때만 OCR 결과를 저장하고 REVIEW_REQUIRED로 바꾼다. */
    public boolean completeOcr(
            long receiptId,
            String provider,
            String merchantName,
            LocalDate transactionDate,
            String currency,
            Long totalAmount,
            String ocrPayload,
            String confidencePayload,
            Instant processedAt) {
        return jdbcTemplate.update(
                """
                UPDATE receipts
                SET status = 'REVIEW_REQUIRED', ocr_provider = ?, merchant_name = ?, transaction_date = ?,
                    currency = ?, total_amount = ?, ocr_payload = ?, confidence_payload = ?,
                    ocr_error_code = NULL, processed_at = ?
                WHERE id = ? AND status = 'PROCESSING'
                """,
                provider,
                merchantName,
                transactionDate == null ? null : Date.valueOf(transactionDate),
                currency,
                totalAmount,
                ocrPayload,
                confidencePayload,
                Timestamp.from(processedAt),
                receiptId) == 1;
    }

    public boolean failOcr(long receiptId, String provider, String errorCode, Instant processedAt) {
        return jdbcTemplate.update(
                """
                UPDATE receipts SET status = 'FAILED', ocr_provider = ?, ocr_error_code = ?, processed_at = ?
                WHERE id = ? AND status = 'PROCESSING'
                """,
                provider,
                errorCode,
                Timestamp.from(processedAt),
                receiptId) == 1;
    }

    public void confirm(
            long receiptId,
            long expenseId,
            String merchantName,
            Instant confirmedAt,
            Instant imageExpiresAt) {
        jdbcTemplate.update(
                """
                UPDATE receipts
                SET status = 'CONFIRMED', expense_id = ?, merchant_name = ?, confirmed_at = ?,
                    image_expires_at = CASE WHEN image_deleted_at IS NULL THEN ? ELSE image_expires_at END
                WHERE id = ? AND status = 'REVIEW_REQUIRED'
                """,
                expenseId,
                merchantName,
                Timestamp.from(confirmedAt),
                Timestamp.from(imageExpiresAt),
                receiptId);
    }

    /** 미확정 영수증을 취소·만료 상태로 바꾸고 이미지 삭제 시각과 미확정 OCR 값을 정리한다. */
    public boolean closeUnconfirmed(long receiptId, String status, Instant now) {
        return jdbcTemplate.update(
                """
                UPDATE receipts
                SET status = ?, image_deleted_at = COALESCE(image_deleted_at, ?),
                    merchant_name = NULL, transaction_date = NULL, currency = NULL, total_amount = NULL,
                    ocr_payload = NULL, confidence_payload = NULL
                WHERE id = ? AND status IN ('UPLOADED', 'PROCESSING', 'REVIEW_REQUIRED', 'FAILED')
                """,
                status,
                Timestamp.from(now),
                receiptId) == 1;
    }

    public void markImageDeleted(long receiptId, Instant now) {
        jdbcTemplate.update(
                "UPDATE receipts SET image_deleted_at = ? WHERE id = ? AND image_deleted_at IS NULL",
                Timestamp.from(now),
                receiptId);
    }

    /** 같은 여행의 다른 영수증 중 같은 파일 해시, 또는 같은 거래일·금액을 가진 것이 있으면 true(FR-REC-06). */
    public boolean hasDuplicateCandidate(ReceiptRecord receipt) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                """
                SELECT EXISTS(
                    SELECT 1 FROM receipts
                    WHERE trip_id = ? AND user_id = ? AND id <> ? AND deleted_at IS NULL
                      AND status NOT IN ('CANCELLED', 'EXPIRED')
                      AND (content_sha256 = ?
                           OR (? IS NOT NULL AND ? IS NOT NULL
                               AND transaction_date = ? AND total_amount = ?))
                )
                """,
                Boolean.class,
                receipt.tripId(),
                receipt.userId(),
                receipt.id(),
                receipt.contentSha256(),
                receipt.transactionDate() == null ? null : Date.valueOf(receipt.transactionDate()),
                receipt.totalAmount(),
                receipt.transactionDate() == null ? null : Date.valueOf(receipt.transactionDate()),
                receipt.totalAmount()));
    }

    /** 업로드 뒤 7일이 지난 미확정 영수증 ID. */
    public List<Long> findExpiredUnconfirmed(Instant uploadedBefore) {
        return jdbcTemplate.query(
                """
                SELECT id FROM receipts
                WHERE status IN ('UPLOADED', 'PROCESSING', 'REVIEW_REQUIRED', 'FAILED')
                  AND uploaded_at <= ? AND deleted_at IS NULL
                ORDER BY id
                """,
                (rs, row) -> rs.getLong("id"),
                Timestamp.from(uploadedBefore));
    }

    /** 보존 기한이 지났지만 아직 이미지가 남은 영수증 ID. */
    public List<Long> findImagesPastExpiry(Instant now) {
        return jdbcTemplate.query(
                """
                SELECT id FROM receipts
                WHERE image_deleted_at IS NULL AND image_expires_at IS NOT NULL AND image_expires_at <= ?
                ORDER BY id
                """,
                (rs, row) -> rs.getLong("id"),
                Timestamp.from(now));
    }

    private static Long nullableLong(ResultSet resultSet, String column) throws SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet resultSet, String column) throws SQLException {
        Timestamp value = resultSet.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
