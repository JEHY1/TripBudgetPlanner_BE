package com.ssafy.planner.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** 업로드 검증이 큰 이미지를 줄여 읽어도 정상 이미지는 받고 깨진 이미지는 거절하는지 확인한다. */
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

    private static byte[] image(String format, int width, int height) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR), format, bytes));
        return bytes.toByteArray();
    }
}
