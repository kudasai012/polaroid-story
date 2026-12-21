package ru.polaroid.story.album;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Bounded wire format for the live viewfinder preview.
 *
 * <p>The photographer sends packed native RGBA pixels, not a second PNG.  The
 * small frame has a fixed size, so both sides can reject malformed chunks
 * before allocating a native image or an unbounded reassembly buffer.</p>
 */
public final class PreviewFrame {
    public static final int WIDTH = 128;
    public static final int HEIGHT = 96;
    public static final int PIXEL_COUNT = WIDTH * HEIGHT;
    public static final int BYTE_COUNT = PIXEL_COUNT * 4;
    public static final int CHUNK_SIZE = 12_000;
    public static final int CHUNK_COUNT = (BYTE_COUNT + CHUNK_SIZE - 1) / CHUNK_SIZE;
    public static final long MIN_INTERVAL_MS = 250L;
    public static final int MAX_STREAMS_PER_CLIENT = 8;

    private PreviewFrame() {}

    public static int chunkLength(int index) {
        if (index < 0 || index >= CHUNK_COUNT) return -1;
        return Math.min(CHUNK_SIZE, BYTE_COUNT - index * CHUNK_SIZE);
    }

    public static boolean validChunk(int index, int total, byte[] bytes) {
        return total == CHUNK_COUNT && index >= 0 && index < total
                && bytes != null && bytes.length == chunkLength(index);
    }

    /** Packs ints without depending on the host CPU's endianness. */
    public static byte[] packPixels(int[] pixels) {
        if (pixels == null || pixels.length != PIXEL_COUNT) {
            throw new IllegalArgumentException("Preview must contain exactly 128×96 pixels");
        }
        byte[] result = new byte[BYTE_COUNT];
        for (int i = 0; i < pixels.length; i++) {
            int color = pixels[i];
            int offset = i * 4;
            result[offset] = (byte) (color >>> 24);
            result[offset + 1] = (byte) (color >>> 16);
            result[offset + 2] = (byte) (color >>> 8);
            result[offset + 3] = (byte) color;
        }
        return result;
    }

    public static int[] unpackPixels(byte[] bytes) {
        if (bytes == null || bytes.length != BYTE_COUNT) {
            throw new IllegalArgumentException("Invalid preview byte count");
        }
        int[] result = new int[PIXEL_COUNT];
        for (int i = 0; i < result.length; i++) {
            int offset = i * 4;
            result[i] = (bytes[offset] & 0xFF) << 24
                    | (bytes[offset + 1] & 0xFF) << 16
                    | (bytes[offset + 2] & 0xFF) << 8
                    | (bytes[offset + 3] & 0xFF);
        }
        return result;
    }

    public static byte[] join(byte[][] chunks) {
        if (chunks == null || chunks.length != CHUNK_COUNT) {
            throw new IllegalArgumentException("Invalid preview chunk count");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream(BYTE_COUNT);
        for (int i = 0; i < chunks.length; i++) {
            byte[] chunk = chunks[i];
            if (chunk == null || chunk.length != chunkLength(i)) {
                throw new IllegalArgumentException("Incomplete preview frame");
            }
            output.writeBytes(chunk);
        }
        byte[] result = output.toByteArray();
        if (result.length != BYTE_COUNT) throw new IllegalArgumentException("Invalid preview size");
        return result;
    }

    public static byte[][] split(byte[] frame) {
        if (frame == null || frame.length != BYTE_COUNT) {
            throw new IllegalArgumentException("Invalid preview size");
        }
        byte[][] result = new byte[CHUNK_COUNT][];
        for (int i = 0; i < result.length; i++) {
            int start = i * CHUNK_SIZE;
            result[i] = Arrays.copyOfRange(frame, start, start + chunkLength(i));
        }
        return result;
    }

    /**
     * Fixed-memory reassembly for one sender. Chunks from the same sequence
     * remain acceptable until that frame completes; older sequences and
     * duplicates of an already completed frame are ignored. A newer sequence
     * replaces an incomplete older frame instead of contaminating it.
     */
    public static final class Reassembly {
        private long sequence;
        private byte[][] chunks;
        private int received;

        public long sequence() {
            return sequence;
        }

        public boolean inProgress() {
            return chunks != null;
        }

        /** Returns a complete frame, or null while incomplete/for a stale chunk. */
        public byte[] accept(long sequence, int index, int total, byte[] bytes) {
            if (sequence <= 0 || !validChunk(index, total, bytes)) {
                throw new IllegalArgumentException("Invalid preview chunk");
            }
            if (chunks == null) {
                if (sequence <= this.sequence) return null;
                start(sequence);
            } else if (sequence != this.sequence) {
                if (sequence < this.sequence) return null;
                start(sequence);
            }
            if (chunks[index] != null) return null;
            chunks[index] = bytes.clone();
            received++;
            if (received != CHUNK_COUNT) return null;

            byte[] complete = join(chunks);
            chunks = null;
            received = 0;
            return complete;
        }

        public void reset() {
            sequence = 0;
            chunks = null;
            received = 0;
        }

        private void start(long newSequence) {
            sequence = newSequence;
            chunks = new byte[CHUNK_COUNT][];
            received = 0;
        }
    }
}
