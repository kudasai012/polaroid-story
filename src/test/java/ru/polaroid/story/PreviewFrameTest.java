package ru.polaroid.story;

import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.PreviewFrame;

import static org.junit.jupiter.api.Assertions.*;

class PreviewFrameTest {
    @Test
    void packedPixelsSurviveSplitJoinAndUnpack() {
        int[] pixels = new int[PreviewFrame.PIXEL_COUNT];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (i * 0x10203041) ^ 0x80FF7F01;
        }
        byte[] packed = PreviewFrame.packPixels(pixels);
        assertEquals(PreviewFrame.BYTE_COUNT, packed.length);
        byte[][] chunks = PreviewFrame.split(packed);
        assertEquals(PreviewFrame.CHUNK_COUNT, chunks.length);
        assertArrayEquals(packed, PreviewFrame.join(chunks));
        assertArrayEquals(pixels, PreviewFrame.unpackPixels(packed));
    }

    @Test
    void reassemblyAcceptsEveryChunkFromTheSameSequence() {
        byte[] packed = PreviewFrame.packPixels(new int[PreviewFrame.PIXEL_COUNT]);
        byte[][] chunks = PreviewFrame.split(packed);
        PreviewFrame.Reassembly reassembly = new PreviewFrame.Reassembly();

        for (int index = 0; index < chunks.length - 1; index++) {
            assertNull(reassembly.accept(7, index, chunks.length, chunks[index]));
        }
        assertArrayEquals(packed,
                reassembly.accept(7, chunks.length - 1, chunks.length, chunks[chunks.length - 1]));
        assertEquals(7, reassembly.sequence());
        assertFalse(reassembly.inProgress());
        assertNull(reassembly.accept(7, 0, chunks.length, chunks[0]),
                "A duplicate of a completed sequence must be stale");
    }

    @Test
    void reassemblyHandlesOutOfOrderChunksAndRejectsStaleSequences() {
        byte[] packed = PreviewFrame.packPixels(new int[PreviewFrame.PIXEL_COUNT]);
        byte[][] chunks = PreviewFrame.split(packed);
        PreviewFrame.Reassembly reassembly = new PreviewFrame.Reassembly();

        assertNull(reassembly.accept(9, 4, chunks.length, chunks[4]));
        assertNull(reassembly.accept(8, 0, chunks.length, chunks[0]),
                "An older sequence must not contaminate the active frame");
        for (int index = 0; index < chunks.length - 2; index++) {
            assertNull(reassembly.accept(9, index, chunks.length, chunks[index]));
        }
        assertArrayEquals(packed, reassembly.accept(9, 3, chunks.length, chunks[3]));

        assertNull(reassembly.accept(10, 0, chunks.length, chunks[0]));
        assertNull(reassembly.accept(11, 1, chunks.length, chunks[1]),
                "A newer sequence replaces an incomplete older frame");
        assertEquals(11, reassembly.sequence());
    }

    @Test
    void malformedChunkDoesNotStartReassembly() {
        PreviewFrame.Reassembly reassembly = new PreviewFrame.Reassembly();
        assertThrows(IllegalArgumentException.class,
                () -> reassembly.accept(1, 0, PreviewFrame.CHUNK_COUNT, new byte[1]));
        assertEquals(0, reassembly.sequence());
        assertFalse(reassembly.inProgress());
    }

    @Test
    void incompleteAndOversizedFramesAreRejected() {
        byte[][] chunks = PreviewFrame.split(new byte[PreviewFrame.BYTE_COUNT]);
        chunks[2] = null;
        assertThrows(IllegalArgumentException.class, () -> PreviewFrame.join(chunks));
        assertThrows(IllegalArgumentException.class,
                () -> PreviewFrame.unpackPixels(new byte[PreviewFrame.BYTE_COUNT - 1]));
        assertThrows(IllegalArgumentException.class,
                () -> PreviewFrame.packPixels(new int[PreviewFrame.PIXEL_COUNT - 1]));
        assertThrows(IllegalArgumentException.class,
                () -> PreviewFrame.split(new byte[PreviewFrame.BYTE_COUNT + 1]));
    }
}
