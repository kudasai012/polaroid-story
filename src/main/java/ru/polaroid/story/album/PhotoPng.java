package ru.polaroid.story.album;

import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Validation shared by the server and client before any native image allocation. */
public final class PhotoPng {
    public static final int WIDTH = 512;
    public static final int HEIGHT = 384;
    public static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_CHUNKS = 4096;
    private static final int MAX_IDAT_CHUNKS = 1024;
    private static final int MAX_INFLATED_BYTES = 2 * 1024 * 1024;
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    private PhotoPng() {}

    /**
     * Rejects truncated files, non-PNG data, unexpected IHDR layouts, bad CRCs and
     * decompression bombs before NativeImage allocates native memory. The zlib stream
     * is inflated through a small fixed buffer and must produce exactly the scanline
     * byte count implied by the fixed 512×384 dimensions and the declared PNG format.
     */
    public static void validate(byte[] png) {
        if (png == null || png.length < 100) {
            throw fail("Получен слишком маленький PNG-файл.");
        }
        if (png.length > MAX_FILE_BYTES) {
            throw fail("Фотография превышает лимит 8 МБ.");
        }
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (png[i] != SIGNATURE[i]) throw fail("Это не PNG-изображение.");
        }

        int offset = SIGNATURE.length;
        int chunkCount = 0;
        boolean header = false;
        boolean imageData = false;
        boolean imageDataEnded = false;
        boolean end = false;
        Header format = null;
        List<int[]> imageDataChunks = new ArrayList<>();
        while (offset < png.length) {
            if (++chunkCount > MAX_CHUNKS) throw fail("Слишком много chunk’ов PNG.");
            if (png.length - offset < 12) throw fail("Обрван chunk PNG.");
            int length = readInt(png, offset);
            if (length < 0 || length > png.length - offset - 12) {
                throw fail("Повреждён размер chunk PNG.");
            }
            int type = offset + 4;
            int data = offset + 8;
            int crcOffset = data + length;
            boolean ihdr = isType(png, type, 'I', 'H', 'D', 'R');
            boolean idat = isType(png, type, 'I', 'D', 'A', 'T');
            boolean iend = isType(png, type, 'I', 'E', 'N', 'D');

            if (!header) {
                if (!ihdr || length != 13) throw fail("Первый chunk PNG должен быть IHDR.");
                format = validateHeader(png, data);
                header = true;
            } else if (ihdr) {
                throw fail("В PNG несколько заголовков IHDR.");
            }
            if (idat) {
                if (imageDataEnded) throw fail("Chunk’и IDAT должны следовать подряд.");
                if (imageDataChunks.size() >= MAX_IDAT_CHUNKS) {
                    throw fail("Слишком много chunk’ов IDAT.");
                }
                imageData = true;
                imageDataChunks.add(new int[]{data, length});
            } else if (imageData && !iend) {
                imageDataEnded = true;
            }
            if (iend) {
                if (length != 0) throw fail("Повреждён завершающий chunk PNG.");
                end = true;
            }

            CRC32 crc = new CRC32();
            crc.update(png, type, length + 4);
            long expected = Integer.toUnsignedLong(readInt(png, crcOffset));
            if (crc.getValue() != expected) throw fail("Контрольная сумма PNG не совпала.");
            offset = crcOffset + 4;
            if (end) {
                if (offset != png.length) throw fail("В PNG есть данные после IEND.");
                break;
            }
        }
        if (!header || !imageData || !end) throw fail("В PNG отсутствуют IHDR, IDAT или IEND.");
        validateImageData(png, imageDataChunks, format);
    }

    private static Header validateHeader(byte[] png, int data) {
        int width = readInt(png, data);
        int height = readInt(png, data + 4);
        if (width != WIDTH || height != HEIGHT) {
            throw fail("Ожидается фотография 512×384, получено " + width + "×" + height + ".");
        }
        int bitDepth = png[data + 8] & 0xFF;
        int colourType = png[data + 9] & 0xFF;
        int interlace = png[data + 12] & 0xFF;
        if (!validBitDepth(bitDepth, colourType)
                || png[data + 10] != 0 || png[data + 11] != 0
                || interlace > 1) {
            throw fail("Неподдерживаемый формат PNG.");
        }
        return new Header(bitDepth, colourType, interlace);
    }

    private static boolean validBitDepth(int depth, int colourType) {
        return switch (colourType) {
            case 0 -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
            case 2, 4, 6 -> depth == 8 || depth == 16;
            case 3 -> depth == 1 || depth == 2 || depth == 4 || depth == 8;
            default -> false;
        };
    }

    private static void validateImageData(byte[] png, List<int[]> chunks, Header header) {
        long expected = inflatedSize(header);
        if (expected <= 0 || expected > MAX_INFLATED_BYTES) {
            throw fail("Неподдерживаемый размер декодированных данных PNG.");
        }

        Inflater inflater = new Inflater();
        byte[] buffer = new byte[8192];
        long total = 0;
        try {
            for (int[] chunk : chunks) {
                int offset = chunk[0];
                int length = chunk[1];
                if (inflater.finished()) {
                    if (length != 0) throw fail("В PNG есть данные после zlib-потока.");
                    continue;
                }
                inflater.setInput(png, offset, length);
                while (!inflater.needsInput() && !inflater.finished()) {
                    int count;
                    try {
                        count = inflater.inflate(buffer);
                    } catch (DataFormatException exception) {
                        throw fail("Повреждён сжатый поток PNG.");
                    }
                    if (count > 0) {
                        total += count;
                        if (total > expected) throw fail("PNG содержит лишние декодированные данные.");
                    } else if (inflater.needsDictionary()) {
                        throw fail("PNG с предустановленным словарём не поддерживается.");
                    } else if (!inflater.finished() && !inflater.needsInput()) {
                        throw fail("Сжатый поток PNG не продвигается.");
                    }
                }
                if (inflater.finished() && inflater.getRemaining() != 0) {
                    throw fail("В PNG есть данные после zlib-потока.");
                }
            }
            if (!inflater.finished()) throw fail("Обрван сжатый поток PNG.");
            if (total != expected) throw fail("Некорректный размер декодированных данных PNG.");
        } finally {
            inflater.end();
        }
    }

    private static long inflatedSize(Header header) {
        long bitsPerPixel = (long) channels(header.colourType) * header.bitDepth;
        if (header.interlace == 0) return passSize(WIDTH, HEIGHT, bitsPerPixel);

        // Adam7: x origin, y origin, x stride, y stride for each of the seven passes.
        int[][] passes = {
                {0, 0, 8, 8}, {4, 0, 8, 8}, {0, 4, 4, 8}, {2, 0, 4, 4},
                {0, 2, 2, 4}, {1, 0, 2, 2}, {0, 1, 1, 2}
        };
        long total = 0;
        for (int[] pass : passes) {
            long width = passLength(WIDTH, pass[0], pass[2]);
            long height = passLength(HEIGHT, pass[1], pass[3]);
            if (width == 0 || height == 0) continue;
            long rowBytes = (width * bitsPerPixel + 7) / 8;
            total += height * (rowBytes + 1);
        }
        return total;
    }

    private static long passSize(long width, long height, long bitsPerPixel) {
        long rowBytes = (width * bitsPerPixel + 7) / 8;
        return height * (rowBytes + 1);
    }

    private static long passLength(int size, int origin, int stride) {
        return size <= origin ? 0 : (size - origin + stride - 1L) / stride;
    }

    private static int channels(int colourType) {
        return switch (colourType) {
            case 0, 3 -> 1;
            case 2 -> 3;
            case 4 -> 2;
            case 6 -> 4;
            default -> throw fail("Неподдерживаемый цветовой тип PNG.");
        };
    }

    public static boolean hasSignature(byte[] png) {
        if (png == null || png.length < SIGNATURE.length) return false;
        for (int i = 0; i < SIGNATURE.length; i++) {
            if (png[i] != SIGNATURE[i]) return false;
        }
        return true;
    }

    private static boolean isType(byte[] bytes, int offset, char a, char b, char c, char d) {
        return bytes[offset] == (byte) a && bytes[offset + 1] == (byte) b
                && bytes[offset + 2] == (byte) c && bytes[offset + 3] == (byte) d;
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) << 24
                | (bytes[offset + 1] & 0xFF) << 16
                | (bytes[offset + 2] & 0xFF) << 8
                | (bytes[offset + 3] & 0xFF);
    }

    private static IllegalArgumentException fail(String message) {
        return new IllegalArgumentException(message);
    }

    private record Header(int bitDepth, int colourType, int interlace) {}
}
