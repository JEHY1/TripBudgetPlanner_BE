package com.ssafy.planner.service;

import com.ssafy.planner.external.ReceiptOcrClient.ReceiptOcrException;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.function.Predicate;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.stereotype.Component;

/**
 * OCR 제공자가 받지 않는 형식(WebP 등)을 OCR 호출 직전에 JPEG로 바꾼다. 저장된 원본 이미지는 건드리지 않고
 * 메모리에서 만든 OCR 입력만 바꾼다. 변환할 수 없으면 {@link #CONVERSION_FAILED}로 실패시켜 기존 OCR 실패 흐름
 * (FAILED → 재시도·직접 입력)으로 보낸다.
 *
 * <p>WebP는 JDK ImageIO가 읽지 못해 TwelveMonkeys `imageio-webp`(BSD-3-Clause, 순수 Java)의 리더를 직접 만든다.
 * ImageIO 전역 레지스트리(ServiceLoader 스캔)에 기대지 않아 실행 jar·스레드 클래스로더와 무관하게 동작한다.
 */
@Component
public class ReceiptOcrImageConverter {
    public static final String CONVERSION_FAILED = "OCR_IMAGE_CONVERSION_FAILED";
    public static final String JPEG = "image/jpeg";
    /** Azure 입력 한도. 화소 수는 업로드와 같은 제한({@link ReceiptImageSize})을 디코딩 전에 확인한다. */
    static final int MAX_SIDE = 10_000;
    private static final float JPEG_QUALITY = 0.92f;

    private final WebPImageReaderSpi webpReaderSpi = new WebPImageReaderSpi();

    /** OCR에 보낼 이미지. `converted`면 원본과 다른 JPEG 바이트다. */
    public record OcrImage(byte[] bytes, String mimeType, boolean converted) {
    }

    /**
     * 제공자가 받는 형식이면 그대로, 아니면 JPEG로 바꿔 돌려준다.
     *
     * @param accepted 제공자가 받는 MIME 형식인지
     * @throws ReceiptOcrException 코드 {@link #CONVERSION_FAILED}
     */
    public OcrImage prepare(byte[] image, String mimeType, Predicate<String> accepted) {
        if (accepted.test(mimeType)) {
            return new OcrImage(image, mimeType, false);
        }
        return new OcrImage(toJpeg(image, mimeType), JPEG, true);
    }

    /** 큰 이미지는 한 장에 수백 MB를 쓰므로 한 번에 한 장만 변환한다. */
    synchronized byte[] toJpeg(byte[] image, String mimeType) {
        if (image == null || image.length == 0) {
            throw new ReceiptOcrException(CONVERSION_FAILED);
        }
        ImageReader reader = null;
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            reader = reader(mimeType);
            if (reader == null || input == null) {
                throw new ReceiptOcrException(CONVERSION_FAILED);
            }
            reader.setInput(input, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            // 제한을 넣기 전에 저장된 큰 사진을 다시 시도해도 메모리를 쓰지 않고 실패한다. 저장 원본은 그대로다.
            if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
                    || ReceiptImageSize.tooLarge(mimeType.toLowerCase(Locale.ROOT), image)) {
                throw new ReceiptOcrException(CONVERSION_FAILED);
            }
            // 애니메이션 WebP는 첫 프레임만 쓴다.
            return encodeJpeg(flatten(reader.read(0)));
        } catch (IOException | RuntimeException exception) {
            if (exception instanceof ReceiptOcrException ocr) {
                throw ocr;
            }
            throw new ReceiptOcrException(CONVERSION_FAILED);
        } finally {
            if (reader != null) {
                reader.dispose();
            }
        }
    }

    private ImageReader reader(String mimeType) throws IOException {
        String normalized = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
        if ("image/webp".equals(normalized)) {
            return webpReaderSpi.createReaderInstance();
        }
        Iterator<ImageReader> readers = ImageIO.getImageReadersByMIMEType(normalized);
        return readers.hasNext() ? readers.next() : null;
    }

    /** JPEG는 투명도가 없으므로 흰 배경에 합성한 RGB로 바꾼다(영수증 배경이 흰색). */
    private static BufferedImage flatten(BufferedImage source) {
        if (source.getType() == BufferedImage.TYPE_3BYTE_BGR || source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        BufferedImage rgb = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return rgb;
    }

    private static byte[] encodeJpeg(BufferedImage image) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByMIMEType(JPEG);
        if (!writers.hasNext()) {
            throw new IOException("no JPEG writer");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream output = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(output);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
