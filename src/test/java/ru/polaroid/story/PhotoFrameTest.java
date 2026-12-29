package ru.polaroid.story;

import org.junit.jupiter.api.Test;
import ru.polaroid.story.album.PhotoFrame;

import static org.junit.jupiter.api.Assertions.*;

class PhotoFrameTest {
    private static final double EPSILON = 1.0e-9;

    @Test
    void minecraftYawAndPitchMatchViewAxes() {
        PhotoFrame.Camera south = new PhotoFrame.Camera(0, 0, 0, 0, 0, 70, 4.0 / 3.0);
        PhotoFrame.Projection forward = PhotoFrame.project(south, new PhotoFrame.Point(0, 0, 5));
        assertEquals(0, forward.x(), EPSILON);
        assertEquals(0, forward.y(), EPSILON);
        assertEquals(5, forward.depth(), EPSILON);

        // Facing +Z, screen-right is -X; +X is screen-left.
        PhotoFrame.Projection right = PhotoFrame.project(south, new PhotoFrame.Point(-1, 0, 5));
        assertTrue(right.x() > 0);
        PhotoFrame.Projection left = PhotoFrame.project(south, new PhotoFrame.Point(1, 0, 5));
        assertTrue(left.x() < 0);
        PhotoFrame.Projection up = PhotoFrame.project(south, new PhotoFrame.Point(0, 1, 5));
        assertTrue(up.y() > 0);
        assertFalse(PhotoFrame.insideCrop(south, new PhotoFrame.Point(0, 0, -1)));

        PhotoFrame.Camera back = new PhotoFrame.Camera(0, 0, 5, 180, 0, 70, 4.0 / 3.0);
        assertTrue(PhotoFrame.insideCrop(back, new PhotoFrame.Point(0, 0, 0)));
    }

    @Test
    void cropUsesFourByThreeDashedRectangleOnWideAndTallWindows() {
        PhotoFrame.Camera wide = new PhotoFrame.Camera(0, 0, 0, 0, 0, 70, 16.0 / 9.0);
        double tangent = Math.tan(Math.toRadians(35));
        double limitX = PhotoFrame.CROP_FRACTION * (4.0 / 3.0) / (16.0 / 9.0);
        double xAtBoundary = 5 * tangent * (16.0 / 9.0) * limitX;
        assertTrue(PhotoFrame.insideCrop(wide, new PhotoFrame.Point(xAtBoundary - 1.0e-6, 0, 5)));
        assertFalse(PhotoFrame.insideCrop(wide, new PhotoFrame.Point(xAtBoundary + 1.0e-6, 0, 5)));

        PhotoFrame.Camera tall = new PhotoFrame.Camera(0, 0, 0, 0, 0, 70, 3.0 / 4.0);
        double limitY = PhotoFrame.CROP_FRACTION * Math.min(1.0, (3.0 / 4.0) / (4.0 / 3.0));
        double yAtBoundary = 5 * tangent * limitY;
        assertTrue(PhotoFrame.insideCrop(tall, new PhotoFrame.Point(0, yAtBoundary - 1.0e-6, 5)));
        assertFalse(PhotoFrame.insideCrop(tall, new PhotoFrame.Point(0, yAtBoundary + 1.0e-6, 5)));
    }

    @Test
    void bodySamplesCoverHeadAndTorsoAndRejectInvalidCamera() {
        var samples = PhotoFrame.upperBodySamples(new PhotoFrame.Point(2, 64, -3), 0.6, 1.8);
        assertEquals(5, samples.size());
        assertEquals(64 + 1.8 * 0.90, samples.get(0).y(), EPSILON);
        assertEquals(64 + 1.8 * 0.50, samples.get(4).y(), EPSILON);
        assertThrows(IllegalArgumentException.class,
                () -> new PhotoFrame.Camera(0, 0, 0, 0, 0, Double.NaN, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new PhotoFrame.Camera(0, 0, 0, 0, 0, 70, 0));
    }
}
