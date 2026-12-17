package com.ssafy.planner.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReceiptRetentionServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Test
    void expiresOldUnconfirmedReceiptsAndDeletesPastDueImages() {
        ReceiptRepository repository = mock(ReceiptRepository.class);
        ReceiptImageStorage storage = mock(ReceiptImageStorage.class);
        when(repository.findExpiredUnconfirmed(NOW.minus(ReceiptService.UNCONFIRMED_RETENTION))).thenReturn(List.of(1L));
        when(repository.findImagesPastExpiry(NOW)).thenReturn(List.of(2L, 3L));
        when(repository.findById(1L)).thenReturn(Optional.of(receipt(1L, "k1")));
        when(repository.findById(2L)).thenReturn(Optional.of(receipt(2L, "k2")));
        when(repository.findById(3L)).thenReturn(Optional.of(receipt(3L, "k3")));
        doThrow(new IllegalStateException("io")).when(storage).delete("k3");

        new ReceiptRetentionService(repository, storage, Clock.fixed(NOW, ZoneId.of("Asia/Seoul"))).purge();

        verify(storage).delete("k1");
        verify(repository).closeUnconfirmed(1L, "EXPIRED", NOW);
        verify(repository).markImageDeleted(2L, NOW);
        verify(repository, never()).markImageDeleted(eq(3L), any());
    }

    private static ReceiptRecord receipt(long id, String key) {
        return new ReceiptRecord(id, 1L, 1L, key, "image/png", 10L, new byte[32], "REVIEW_REQUIRED",
                null, null, null, null, null, null, null, NOW, null, null, null, null);
    }
}
