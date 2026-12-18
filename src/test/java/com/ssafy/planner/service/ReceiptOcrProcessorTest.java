package com.ssafy.planner.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ssafy.planner.external.ReceiptImageStorage;
import com.ssafy.planner.external.ReceiptOcrClient;
import com.ssafy.planner.external.ReceiptOcrClient.OcrResult;
import com.ssafy.planner.model.ReceiptRecord;
import com.ssafy.planner.repository.ReceiptRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

/** OCR 처리기의 WebP 변환 경로: 원본은 그대로 두고 OCR 입력만 JPEG, 변환 실패는 FAILED. */
class ReceiptOcrProcessorTest {
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");

    private final ReceiptRepository repository = mock(ReceiptRepository.class);
    private final ReceiptImageStorage storage = mock(ReceiptImageStorage.class);
    private final ReceiptOcrClient client = mock(ReceiptOcrClient.class);
    private ReceiptOcrProcessor processor;

    @BeforeEach
    void setUp() {
        when(client.providerName()).thenReturn("fake");
        when(client.accepts(anyString())).thenAnswer(call -> "image/jpeg".equals(call.getArgument(0)));
        processor = new ReceiptOcrProcessor(repository, storage, client, new ReceiptOcrImageConverter(),
                JsonMapper.builder().build(), Clock.fixed(NOW, ZoneId.of("UTC")));
        when(repository.findById(1L)).thenReturn(Optional.of(receipt("image/webp")));
    }

    @Test
    void sendsConvertedJpegToProviderAndKeepsStoredOriginal() throws Exception {
        byte[] webp = ReceiptOcrImageConverterTest.resource("receipt-lossy.webp");
        when(storage.read("k")).thenReturn(Optional.of(webp));
        when(client.recognize(any(), eq("image/jpeg"))).thenReturn(OcrResult.empty());

        processor.process(1L);

        ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
        verify(client).recognize(sent.capture(), eq("image/jpeg"));
        org.junit.jupiter.api.Assertions.assertEquals("image/jpeg", ReceiptService.detectMimeType(sent.getValue()));
        verify(storage, never()).store(anyString(), any());
        verify(repository).completeOcr(eq(1L), eq("fake"), any(), any(), any(), any(), anyString(), any(), eq(NOW));
    }

    @Test
    void conversionFailureUsesExistingFailedFlowWithoutCallingProvider() throws Exception {
        when(storage.read("k")).thenReturn(Optional.of(ReceiptOcrImageConverterTest.resource("corrupt.webp")));

        processor.process(1L);

        verify(client, never()).recognize(any(), anyString());
        verify(repository).failOcr(1L, "fake", "OCR_IMAGE_CONVERSION_FAILED", NOW);
    }

    @Test
    void retryOfStoredLargeImageFailsSafelyAndKeepsOriginal() throws Exception {
        for (byte[] stored : new byte[][] {
                ReceiptOcrImageConverterTest.resource("oversized.webp"), ReceiptOcrImageConverterTest.hiddenLargeWebp()}) {
            org.mockito.Mockito.clearInvocations(repository);
            when(storage.read("k")).thenReturn(Optional.of(stored));

            processor.process(1L);

            verify(repository).failOcr(1L, "fake", "OCR_IMAGE_CONVERSION_FAILED", NOW);
        }
        verify(client, never()).recognize(any(), anyString());
        verify(storage, never()).delete(anyString());
        verify(storage, never()).store(anyString(), any());
    }

    private static ReceiptRecord receipt(String mimeType) {
        return new ReceiptRecord(1L, 10L, 20L, "k", mimeType, 546, new byte[32], "PROCESSING",
                null, null, null, null, null, null, null, NOW, null, null, null, null);
    }
}
