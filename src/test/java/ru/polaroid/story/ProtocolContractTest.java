package ru.polaroid.story;

import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.AchievementCatalog;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.album.PhotoPng;
import ru.polaroid.story.album.PreviewFrame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keeps the wire/storage contract explicit instead of relying on scattered literals. */
class ProtocolContractTest {
    @Test
    void groupAndCaptureLimitsMatchThePrototypeContract() {
        assertEquals(8.0, AlbumServer.GROUP_RADIUS);
        assertEquals(40_000L, AlbumServer.CAPTURE_COOLDOWN_MS);
        assertEquals(8, AlbumServer.MAX_PARTICIPANTS);
        assertEquals(8, AlbumServer.ALBUM_SYNC_PAGE_SIZE);
        assertEquals(5_000L, AchievementCatalog.DISPLAY_MS);
    }

    @Test
    void radiusAndCooldownUseExactInclusiveAndExclusiveBoundaries() {
        double radiusSquared = AlbumServer.GROUP_RADIUS * AlbumServer.GROUP_RADIUS;
        assertTrue(AlbumServer.isWithinGroupRadius(0.0));
        assertTrue(AlbumServer.isWithinGroupRadius(radiusSquared), "Exactly 8 blocks is allowed");
        assertFalse(AlbumServer.isWithinGroupRadius(Math.nextUp(radiusSquared)),
                "The next representable distance beyond 8 blocks is rejected");
        assertFalse(AlbumServer.isWithinGroupRadius(Double.NaN));

        assertFalse(AlbumServer.isCooldownActive(50_000L, null));
        assertTrue(AlbumServer.isCooldownActive(50_000L, 10_001L), "39,999 ms is still cooling down");
        assertFalse(AlbumServer.isCooldownActive(50_000L, 10_000L), "Exactly 40 seconds is allowed");

        assertFalse(AlbumServer.isPreviewRelayRateLimited(10_000L, null));
        assertTrue(AlbumServer.isPreviewRelayRateLimited(10_000L, 9_751L),
                "249 ms since the last relay is still rate limited");
        assertFalse(AlbumServer.isPreviewRelayRateLimited(10_000L, 9_750L),
                "Exactly 250 ms since the last relay is allowed");
    }

    @Test
    void participantCapacityStopsBeforeNinthMember() {
        assertFalse(AlbumServer.hasParticipantCapacity(0), "Photographer must occupy the first slot");
        for (int size = 1; size < AlbumServer.MAX_PARTICIPANTS; size++) {
            assertTrue(AlbumServer.hasParticipantCapacity(size), "Can add to group of " + size);
        }
        assertFalse(AlbumServer.hasParticipantCapacity(AlbumServer.MAX_PARTICIPANTS),
                "A group of 8 cannot accept a ninth participant");
        assertFalse(AlbumServer.hasParticipantCapacity(AlbumServer.MAX_PARTICIPANTS + 1));
    }

    @Test
    void imageAndChunkLimitsMatchThePrototypeContract() {
        assertEquals(12_000, AlbumServer.CHUNK_SIZE);
        assertEquals(512, PhotoPng.WIDTH);
        assertEquals(384, PhotoPng.HEIGHT);
        assertEquals(8 * 1024 * 1024, PhotoPng.MAX_FILE_BYTES);
        assertEquals(PhotoPng.MAX_FILE_BYTES, AlbumServer.MAX_IMAGE_BYTES);
    }

    @Test
    void previewHasFixedBoundedChunksAndInterval() {
        assertEquals(128, PreviewFrame.WIDTH);
        assertEquals(96, PreviewFrame.HEIGHT);
        assertEquals(128 * 96 * 4, PreviewFrame.BYTE_COUNT);
        assertEquals(5, PreviewFrame.CHUNK_COUNT);
        assertEquals(250L, PreviewFrame.MIN_INTERVAL_MS);
        assertEquals(8, PreviewFrame.MAX_STREAMS_PER_CLIENT);
        for (int index = 0; index < PreviewFrame.CHUNK_COUNT; index++) {
            assertTrue(PreviewFrame.validChunk(index, PreviewFrame.CHUNK_COUNT,
                    new byte[PreviewFrame.chunkLength(index)]));
        }
        assertFalse(PreviewFrame.validChunk(0, PreviewFrame.CHUNK_COUNT - 1,
                new byte[PreviewFrame.CHUNK_SIZE]));
        assertFalse(PreviewFrame.validChunk(0, PreviewFrame.CHUNK_COUNT, new byte[1]));
        assertFalse(PreviewFrame.validChunk(PreviewFrame.CHUNK_COUNT, PreviewFrame.CHUNK_COUNT,
                new byte[PreviewFrame.CHUNK_SIZE]));
    }
}
