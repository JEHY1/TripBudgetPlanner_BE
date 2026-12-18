package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ssafy.planner.exception.ApiException;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/** 업로드 검증이 큰 이미지를 줄여 읽어도 정상 이미지는 받고, 깨진 이미지와 4,000만 화소를 넘는 이미지는 거절하는지 확인한다. */
class ReceiptImageValidationTest {

    @Test
    void acceptsImagesOfAnySize() throws IOException {
        for (String format : new String[] {"jpeg", "png"}) {
            assertTrue(ReceiptService.decodable("image/" + format, image(format, 1, 1)), format);
            assertTrue(ReceiptService.decodable("image/" + format, image(format, 40, 30)), format);
            // 줄여 읽는 크기(2백만 픽셀 초과)와 한쪽만 긴 이미지
            assertTrue(ReceiptService.decodable("image/" + format, image(format, 4000, 3000)), format);
            assertTrue(ReceiptService.decodable("image/" + format, image(format, 3, 60_000)), format);
        }
    }

    @Test
    void rejectsBrokenImages() throws IOException {
        for (int[] size : new int[][] {{40, 30}, {4000, 3000}}) {
            byte[] png = image("png", size[0], size[1]);
            assertFalse(ReceiptService.decodable("image/png", Arrays.copyOf(png, png.length / 2)));
            assertFalse(ReceiptService.decodable("image/jpeg", Arrays.copyOf(image("jpeg", size[0], size[1]), 20)));
        }
        assertFalse(ReceiptService.decodable("image/png", "not an image".getBytes()));
    }

    @Test
    void acceptsExactlyFortyMegapixelsAndRejectsAbove() throws IOException {
        for (String format : new String[] {"jpeg", "png"}) {
            String mimeType = "image/" + format;
            assertEquals(mimeType, validate(mimeType, gray(format, 8000, 5000)).mimeType());
            assertTooLarge(mimeType, gray(format, 8001, 5000));
            assertTooLarge(mimeType, gray(format, 5000, 8001));
        }
        for (String bitstream : new String[] {"VP8 ", "VP8L"}) {
            assertEquals("image/webp", validate("image/webp", webp(frame(bitstream, 8000, 5000))).mimeType());
            assertTooLarge("image/webp", webp(frame(bitstream, 8001, 5000)));
            assertTooLarge("image/webp", webp(frame(bitstream, 5000, 8001)));
        }
    }

    @Test
    void rejectsSmallFilesDeclaringHugeDimensionsWithoutOverflow() throws IOException {
        byte[] png = image("png", 8, 8);
        // 65,536 x 65,536은 int 곱셈이면 0, 최댓값끼리의 곱은 1이 된다.
        assertTooLarge("image/png", pngDeclaring(png, 65_536, 65_536));
        assertTooLarge("image/png", pngDeclaring(png, Integer.MAX_VALUE, Integer.MAX_VALUE));
        // 화소 수는 제한 안이지만 한 줄을 펼치는 데 수백 MB가 드는 파일
        assertTooLarge("image/png", pngDeclaring(png, 40_000_000, 1));
        assertTooLarge("image/jpeg", jpegDeclaring(image("jpeg", 8, 8), 60_000, 60_000));
        assertTooLarge("image/webp", webp(frame("VP8 ", 16_383, 16_383)));
        assertTooLarge("image/webp", webp(frame("VP8L", 16_384, 16_384)));
        assertTooLarge("image/webp", webp(canvas(1 << 24, 1 << 24)));
    }

    @Test
    void webpCannotHideLargeFramesBehindSmallCanvas() {
        for (String bitstream : new String[] {"VP8 ", "VP8L"}) {
            byte[] huge = frame(bitstream, 16_000, 16_000);
            assertTooLarge("image/webp", webp(canvas(8, 8), huge));
            assertTooLarge("image/webp", webp(canvas(8, 8), chunk("EXIF", new byte[3]), frame(bitstream, 8, 8), huge));
            assertTooLarge("image/webp", webp(canvas(8, 8), animation(8, 8, huge)));
        }
        assertTooLarge("image/webp", webp(canvas(8, 8), animation(16_000, 16_000, frame("VP8 ", 8, 8))));
        assertEquals("image/webp", validate("image/webp",
                webp(canvas(8, 8), animation(8, 8, frame("VP8 ", 8, 8)))).mimeType());
    }

    @Test
    void secondHeaderCannotEnlargeJpegOrPng() throws IOException {
        // JPEG 크기(SOF)를 작은 값, 큰 값 순서로 두 번 적으면 디코더가 거절한다.
        byte[] small = image("jpeg", 8, 8);
        int sof = jpegSizeSegment(small);
        int length = 2 + ((small[sof + 2] & 0xFF) << 8 | small[sof + 3] & 0xFF);
        byte[] segment = Arrays.copyOfRange(jpegDeclaring(small, 60_000, 60_000), sof, sof + length);
        assertInvalid("image/jpeg", insert(small, sof + length, segment));

        // PNG 디코더는 맨 앞 IHDR만 쓴다.
        byte[] png = image("png", 8, 8);
        byte[] twice = insert(png, 33, Arrays.copyOfRange(pngDeclaring(png, 60_000, 60_000), 8, 33));
        assertEquals(8, ImageIO.read(new java.io.ByteArrayInputStream(twice)).getWidth());
    }

    @Test
    void unreadableSizeIsInvalidImage() throws IOException {
        assertInvalid("image/png", Arrays.copyOf(image("png", 8, 8), 12));
        assertInvalid("image/png", pngDeclaring(image("png", 8, 8), 0, 8));
        assertInvalid("image/jpeg", Arrays.copyOf(image("jpeg", 8, 8), 20));
        assertInvalid("image/webp", webp());
        assertInvalid("image/webp", webp(chunk("JUNK", new byte[40])));
        assertInvalid("image/webp", webp(new byte[] {'V', 'P', '8', ' ', 10, 0, 0, 0, 1, 2, 3}));
    }

    private static ReceiptService.UploadedImage validate(String mimeType, byte[] bytes) {
        return ReceiptService.validateImage(new MockMultipartFile("file", "receipt", mimeType, bytes));
    }

    private static void assertTooLarge(String mimeType, byte[] bytes) {
        ApiException exception = assertThrows(ApiException.class, () -> validate(mimeType, bytes));
        assertEquals("IMAGE_DIMENSIONS_TOO_LARGE", exception.code());
        assertEquals(413, exception.status().value());
    }

    private static void assertInvalid(String mimeType, byte[] bytes) {
        ApiException exception = assertThrows(ApiException.class, () -> validate(mimeType, bytes));
        assertEquals("INVALID_IMAGE", exception.code());
    }

    /** PNG 머리말(IHDR)의 크기만 바꾼다. */
    private static byte[] pngDeclaring(byte[] png, int width, int height) {
        byte[] changed = png.clone();
        ByteBuffer.wrap(changed).putInt(16, width).putInt(20, height);
        CRC32 crc = new CRC32();
        crc.update(changed, 12, 17);
        ByteBuffer.wrap(changed).putInt(29, (int) crc.getValue());
        return changed;
    }

    private static byte[] jpegDeclaring(byte[] jpeg, int width, int height) {
        byte[] changed = jpeg.clone();
        ByteBuffer.wrap(changed).putShort(jpegSizeSegment(jpeg) + 5, (short) height)
                .putShort(jpegSizeSegment(jpeg) + 7, (short) width);
        return changed;
    }

    private static int jpegSizeSegment(byte[] jpeg) {
        for (int at = 2; ; at += 2 + ((jpeg[at + 2] & 0xFF) << 8 | jpeg[at + 3] & 0xFF)) {
            if ((jpeg[at + 1] & 0xFF) == 0xC0) {
                return at;
            }
        }
    }

    private static byte[] insert(byte[] bytes, int at, byte[] inserted) {
        return ByteBuffer.allocate(bytes.length + inserted.length)
                .put(bytes, 0, at).put(inserted).put(bytes, at, bytes.length - at).array();
    }

    static byte[] webp(byte[]... chunks) {
        int length = Arrays.stream(chunks).mapToInt(each -> each.length).sum();
        ByteBuffer out = ByteBuffer.allocate(12 + length).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes()).putInt(4 + length).put("WEBP".getBytes());
        for (byte[] chunk : chunks) {
            out.put(chunk);
        }
        return out.array();
    }

    private static byte[] chunk(String name, byte[] data) {
        return ByteBuffer.allocate(8 + data.length + data.length % 2).order(ByteOrder.LITTLE_ENDIAN)
                .put(name.getBytes()).putInt(data.length).put(data).array();
    }

    static byte[] canvas(int width, int height) {
        ByteBuffer data = ByteBuffer.allocate(10);
        putUint24(data.position(4), width - 1);
        putUint24(data, height - 1);
        return chunk("VP8X", data.array());
    }

    static byte[] animation(int width, int height, byte[] frame) {
        ByteBuffer data = ByteBuffer.allocate(16 + frame.length);
        putUint24(data.position(6), width - 1);
        putUint24(data, height - 1);
        return chunk("ANMF", data.position(16).put(frame).array());
    }

    /** 크기만 맞고 내용은 빈 손실(VP8)·무손실(VP8L) 비트스트림 */
    static byte[] frame(String bitstream, int width, int height) {
        ByteBuffer data = ByteBuffer.allocate(4_000).order(ByteOrder.LITTLE_ENDIAN);
        if ("VP8 ".equals(bitstream)) {
            data.put(new byte[] {0x10, 0, 0, (byte) 0x9D, 1, 0x2A}).putShort((short) width).putShort((short) height);
        } else {
            data.put((byte) 0x2F).putInt(width - 1 | height - 1 << 14);
        }
        return chunk(bitstream, data.array());
    }

    private static void putUint24(ByteBuffer out, int value) {
        out.put((byte) value).put((byte) (value >> 8)).put((byte) (value >> 16));
    }

    private static byte[] gray(String format, int width, int height) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY), format, bytes));
        return bytes.toByteArray();
    }

    private static byte[] image(String format, int width, int height) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR), format, bytes));
        return bytes.toByteArray();
    }
}
