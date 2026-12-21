package ru.polaroid.story;

import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.PhotoPng;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.*;

class PhotoPngTest {
    @Test
    void acceptsCanonicalPolaroidPng() {
        byte[] png = png(PhotoPng.WIDTH, PhotoPng.HEIGHT);
        assertTrue(PhotoPng.hasSignature(png));
        assertDoesNotThrow(() -> PhotoPng.validate(png));
    }

    @Test
    void acceptsZlibStreamSplitAcrossIdatChunks() {
        byte[] png = png(PhotoPng.WIDTH, PhotoPng.HEIGHT,
                scanlines(PhotoPng.WIDTH, PhotoPng.HEIGHT), true);
        assertDoesNotThrow(() -> PhotoPng.validate(png));
    }

    @Test
    void rejectsWrongDimensionsBeforeDecode() {
        byte[] png = png(1024, 768);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> PhotoPng.validate(png));
        assertTrue(error.getMessage().contains("512"));
    }

    @Test
    void rejectsTruncationAndBadCrc() {
        byte[] png = png(PhotoPng.WIDTH, PhotoPng.HEIGHT);
        byte[] truncated = new byte[png.length - 1];
        System.arraycopy(png, 0, truncated, 0, truncated.length);
        assertThrows(IllegalArgumentException.class, () -> PhotoPng.validate(truncated));

        byte[] corrupt = png.clone();
        corrupt[corrupt.length - 1] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> PhotoPng.validate(corrupt));
    }

    @Test
    void rejectsNonPngAndOversizedInput() {
        assertThrows(IllegalArgumentException.class, () -> PhotoPng.validate(new byte[128]));
        assertThrows(IllegalArgumentException.class,
                () -> PhotoPng.validate(new byte[PhotoPng.MAX_FILE_BYTES + 1]));
    }

    @Test
    void rejectsDecompressionBombAndShortInflatedData() {
        byte[] tooMuch = png(PhotoPng.WIDTH, PhotoPng.HEIGHT, new byte[2 * 1024 * 1024]);
        IllegalArgumentException bomb = assertThrows(IllegalArgumentException.class,
                () -> PhotoPng.validate(tooMuch));
        assertTrue(bomb.getMessage().contains("лишние"), bomb.getMessage());

        byte[] shortBytes = new byte[1024];
        for (int i = 0; i < shortBytes.length; i++) shortBytes[i] = (byte) (i * 31 + 17);
        byte[] tooLittle = png(PhotoPng.WIDTH, PhotoPng.HEIGHT, shortBytes);
        IllegalArgumentException shortData = assertThrows(IllegalArgumentException.class,
                () -> PhotoPng.validate(tooLittle));
        assertTrue(shortData.getMessage().contains("размер"), shortData.getMessage());
    }

    /** Creates a real RGBA PNG without relying on AWT or a client-only image class. */
    private static byte[] png(int width, int height) {
        return png(width, height, scanlines(width, height), false);
    }

    private static byte[] png(int width, int height, byte[] scanlines) {
        return png(width, height, scanlines, false);
    }

    private static byte[] png(int width, int height, byte[] scanlines, boolean splitIdat) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10});
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        writeInt(header, width);
        writeInt(header, height);
        header.write(8); // bit depth
        header.write(6); // RGBA
        header.write(0); // compression
        header.write(0); // filter
        header.write(0); // no interlace
        chunk(output, "IHDR", header.toByteArray());

        byte[] compressed = deflate(scanlines);
        if (splitIdat && compressed.length > 2) {
            int middle = compressed.length / 2;
            chunk(output, "IDAT", Arrays.copyOfRange(compressed, 0, middle));
            chunk(output, "IDAT", Arrays.copyOfRange(compressed, middle, compressed.length));
        } else {
            chunk(output, "IDAT", compressed);
        }
        chunk(output, "IEND", new byte[0]);
        return output.toByteArray();
    }

    private static byte[] scanlines(int width, int height) {
        byte[] scanlines = new byte[height * (1 + width * 4)];
        for (int y = 0; y < height; y++) {
            int row = y * (1 + width * 4);
            scanlines[row] = 0; // filter None
            for (int x = 0; x < width; x++) {
                int pixel = row + 1 + x * 4;
                scanlines[pixel] = (byte) (x * 17 + y * 3);
                scanlines[pixel + 1] = (byte) (x * 5 + y * 11);
                scanlines[pixel + 2] = (byte) (x + y);
                scanlines[pixel + 3] = (byte) 255;
            }
        }
        return scanlines;
    }

    private static byte[] deflate(byte[] scanlines) {
        Deflater deflater = new Deflater();
        deflater.setInput(scanlines);
        deflater.finish();
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            int count = deflater.deflate(buffer);
            compressed.write(buffer, 0, count);
        }
        deflater.end();
        return compressed.toByteArray();
    }

    private static void chunk(ByteArrayOutputStream output, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        writeInt(output, data.length);
        output.writeBytes(typeBytes);
        output.writeBytes(data);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        writeInt(output, (int) crc.getValue());
    }

    private static void writeInt(ByteArrayOutputStream output, int value) {
        output.write((value >>> 24) & 0xFF);
        output.write((value >>> 16) & 0xFF);
        output.write((value >>> 8) & 0xFF);
        output.write(value & 0xFF);
    }
}
