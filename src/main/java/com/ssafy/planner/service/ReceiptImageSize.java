package com.ssafy.planner.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * 픽셀을 펼치지 않고 파일 머리말에 적힌 크기만 읽는다(결정 D33). 업로드 검증과 OCR 변환이 같은 제한을 쓴다.
 *
 * <p>JPEG·PNG는 디코더가 픽셀을 펼칠 때 쓰는 값과 같은 값을 JDK 리더에서 읽는다. WebP는 파일 하나에 크기가 여러 번
 * 나오고(캔버스, 애니메이션 프레임, 실제 비트스트림) 디코더는 비트스트림에 적힌 크기로 메모리를 잡는다.
 * 캔버스만 작게 적어 제한을 피하지 못하게 모두 읽고, 하나라도 넘으면 큰 것으로 본다.
 */
final class ReceiptImageSize {
    /** 가로 x 세로의 최댓값. 이 값까지는 받는다. */
    static final long MAX_PIXELS = 40_000_000L;
    /**
     * 한 변의 최댓값(JPEG 형식의 한도와 같다). PNG 디코더는 한 줄을 통째로 펼치므로, 40,000,000 x 1처럼 화소 수는
     * 제한 안이지만 가로가 극단적으로 긴 파일도 수백 MB를 쓴다.
     */
    static final int MAX_SIDE = 65_535;

    private static final int VP8 = fourCC("VP8 ");
    private static final int VP8L = fourCC("VP8L");
    private static final int VP8X = fourCC("VP8X");
    private static final int ANMF = fourCC("ANMF");

    private boolean found;
    private boolean tooLarge;

    private ReceiptImageSize() {
    }

    /**
     * 파일에 적힌 크기 중 하나라도 제한을 넘는지 본다.
     *
     * @throws IOException 크기를 읽을 수 없을 때
     */
    static boolean tooLarge(String mimeType, byte[] image) throws IOException {
        ReceiptImageSize size = new ReceiptImageSize();
        if ("image/webp".equals(mimeType)) {
            size.readWebp(image);
        } else {
            size.readWithImageIo(image);
        }
        if (!size.found) {
            throw new IOException("no image size");
        }
        return size.tooLarge;
    }

    private void add(long width, long height) {
        if (width > 0 && height > 0) {
            found = true;
            // 한 변은 32비트를 넘지 않으므로 long 곱셈은 넘치지 않는다.
            tooLarge |= width > MAX_SIDE || height > MAX_SIDE || width * height > MAX_PIXELS;
        }
    }

    private void readWithImageIo(byte[] image) throws IOException {
        ImageReader reader = null;
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(image))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("no image reader");
            }
            reader = readers.next();
            reader.setInput(input, true, true);
            add(reader.getWidth(0), reader.getHeight(0));
        } catch (RuntimeException exception) {
            throw new IOException("broken image header", exception);
        } finally {
            if (reader != null) {
                reader.dispose();
            }
        }
    }

    private void readWebp(byte[] image) {
        if (image.length < 20) {
            return;
        }
        // 첫 청크는 RIFF 길이와 관계없이 디코더가 읽는다.
        long end = Math.max(13, 8 + uint32(image, 4));
        readWebpChunks(image, 12, Math.min(end, image.length));
    }

    /** start부터 이어지는 RIFF 청크에 적힌 크기를 모두 본다. ANMF(애니메이션 프레임) 안에는 청크가 다시 들어 있다. */
    private void readWebpChunks(byte[] image, long start, long end) {
        for (long at = start; at < end && at + 8 <= image.length; ) {
            int chunk = (int) uint32(image, (int) at);
            long length = uint32(image, (int) at + 4);
            int data = (int) at + 8;
            if (chunk == VP8X && data + 10 <= image.length) {
                add(1L + uint24(image, data + 4), 1L + uint24(image, data + 7));
            } else if (chunk == ANMF && data + 16 <= image.length) {
                add(1L + uint24(image, data + 6), 1L + uint24(image, data + 9));
                readWebpFrame(image, data + 16L, Math.min(data + length, image.length));
            } else {
                readWebpBitstream(image, chunk, data);
            }
            at = data + length + (length & 1);
        }
    }

    private void readWebpFrame(byte[] image, long start, long end) {
        for (long at = start; at < end && at + 8 <= image.length; ) {
            long length = uint32(image, (int) at + 4);
            int data = (int) at + 8;
            readWebpBitstream(image, (int) uint32(image, (int) at), data);
            at = data + length + (length & 1);
        }
    }

    private void readWebpBitstream(byte[] image, int chunk, int data) {
        if (chunk == VP8 && data + 10 <= image.length) {
            long size = uint32(image, data + 6);
            add(size & 0x3FFF, (size >> 16) & 0x3FFF);
        } else if (chunk == VP8L && data + 5 <= image.length) {
            long size = uint32(image, data + 1);
            add(1 + (size & 0x3FFF), 1 + ((size >> 14) & 0x3FFF));
        }
    }

    private static int fourCC(String name) {
        return name.charAt(0) | name.charAt(1) << 8 | name.charAt(2) << 16 | name.charAt(3) << 24;
    }

    private static int uint24(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | (bytes[at + 1] & 0xFF) << 8 | (bytes[at + 2] & 0xFF) << 16;
    }

    private static long uint32(byte[] bytes, int at) {
        return uint24(bytes, at) | (bytes[at + 3] & 0xFFL) << 24;
    }
}
