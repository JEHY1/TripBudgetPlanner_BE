package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.external.ReceiptOcrClient.ReceiptOcrException;
import com.ssafy.planner.service.ReceiptOcrImageConverter.OcrImage;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** WebP 샘플(src/test/resources/ocr/*.webp, Pillow로 생성)로 OCR 입력 변환을 확인한다. */
class ReceiptOcrImageConverterTest {
    private static final Predicate<String> JPEG_PNG_ONLY = mime -> "image/jpeg".equals(mime) || "image/png".equals(mime);

    private final ReceiptOcrImageConverter converter = new ReceiptOcrImageConverter();

    @Test
    void convertsLossyWebpToDecodableJpegOfSameSize() throws IOException {
        byte[] webp = resource("receipt-lossy.webp");

        OcrImage prepared = converter.prepare(webp, "image/webp", JPEG_PNG_ONLY);

        assertTrue(prepared.converted());
        assertEquals("image/jpeg", prepared.mimeType());
        assertEquals(ReceiptService.detectMimeType(prepared.bytes()), "image/jpeg");
        BufferedImage jpeg = ImageIO.read(new ByteArrayInputStream(prepared.bytes()));
        assertNotNull(jpeg);
        assertEquals(120, jpeg.getWidth());
        assertEquals(200, jpeg.getHeight());
        // 흰 배경 위 검은 줄 패턴이 남아 있다(첫 줄은 y=10~18).
        assertTrue(luminance(jpeg.getRGB(5, 5)) > 200, "배경은 흰색");
        assertTrue(luminance(jpeg.getRGB(60, 14)) < 60, "글자 줄은 검은색");
    }

    @Test
    void flattensTransparentLosslessWebpOntoWhite() throws IOException {
        OcrImage prepared = converter.prepare(resource("receipt-alpha-lossless.webp"), "image/webp", JPEG_PNG_ONLY);

        BufferedImage jpeg = ImageIO.read(new ByteArrayInputStream(prepared.bytes()));
        assertEquals(40, jpeg.getWidth());
        int red = jpeg.getRGB(5, 15);
        assertTrue(((red >> 16) & 0xFF) > 200 && ((red >> 8) & 0xFF) < 60, "불투명 영역은 빨간색");
        assertTrue(luminance(jpeg.getRGB(35, 15)) > 230, "투명 영역은 흰색으로 합성");
    }

    @Test
    void passesAcceptedFormatsThroughWithoutCopying() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1};

        OcrImage prepared = converter.prepare(jpeg, "image/jpeg", JPEG_PNG_ONLY);

        assertFalse(prepared.converted());
        assertSame(jpeg, prepared.bytes());
        assertEquals("image/jpeg", prepared.mimeType());
        // local 제공자처럼 모든 형식을 받으면 WebP도 그대로 둔다.
        assertFalse(converter.prepare(new byte[] {1}, "image/webp", mime -> true).converted());
    }

    @Test
    void corruptOrTruncatedWebpFailsWithConversionCode() throws IOException {
        byte[] valid = resource("receipt-lossy.webp");
        assertConversionFails(resource("corrupt.webp"), "image/webp");
        assertConversionFails(Arrays.copyOf(valid, valid.length / 2), "image/webp");
        assertConversionFails(new byte[0], "image/webp");
        assertConversionFails("RIFF\0\0\0\0WEBPjunk".getBytes(), "image/webp");
    }

    @Test
    void oversizedOrUnknownFormatsFail() throws IOException {
        assertConversionFails(resource("oversized.webp"), "image/webp");
        assertConversionFails(hiddenLargeWebp(), "image/webp");
        assertConversionFails(new byte[] {1, 2, 3}, "image/heic");
        assertConversionFails(new byte[] {1, 2, 3}, null);
    }

    /** 캔버스와 첫 프레임은 정상(120 x 200)이고 뒤에 4,000만 화소를 넘는 프레임이 붙은 파일. 첫 프레임만 보면 읽을 수 있다. */
    static byte[] hiddenLargeWebp() throws IOException {
        byte[] lossy = resource("receipt-lossy.webp");
        return ReceiptImageValidationTest.webp(ReceiptImageValidationTest.canvas(120, 200),
                Arrays.copyOfRange(lossy, 12, lossy.length),
                ReceiptImageValidationTest.animation(8001, 5000, new byte[0]));
    }

    private void assertConversionFails(byte[] bytes, String mimeType) {
        ReceiptOcrException exception = assertThrows(ReceiptOcrException.class,
                () -> converter.prepare(bytes, mimeType, JPEG_PNG_ONLY));
        assertEquals("OCR_IMAGE_CONVERSION_FAILED", exception.code());
    }

    private static int luminance(int rgb) {
        return (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF)) / 3;
    }

    static byte[] resource(String name) throws IOException {
        try (InputStream in = ReceiptOcrImageConverterTest.class.getResourceAsStream("/ocr/" + name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    @Test
    void resourceHelperReadsSamples() throws IOException {
        assertArrayEquals("RIFF".getBytes(), Arrays.copyOf(resource("receipt-lossy.webp"), 4));
    }
}
