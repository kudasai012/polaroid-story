package ru.polaroid.story.album;

import java.util.List;

/**
 * Pure projection math for the centered 4:3 crop used by both the viewfinder
 * and the final PNG. The server combines this with world raycasts; keeping the
 * math here makes the frame boundaries deterministic and unit-testable.
 */
public final class PhotoFrame {
    public static final double CROP_FRACTION = 0.84;
    public static final double ASPECT = 4.0 / 3.0;
    private static final double MIN_DEPTH = 0.05;

    private PhotoFrame() {}

    public record Camera(double x, double y, double z, double yaw, double pitch,
                         double fovDegrees, double aspect) {
        public Camera {
            if (!finite(x) || !finite(y) || !finite(z) || !finite(yaw) || !finite(pitch)
                    || !finite(fovDegrees) || !finite(aspect)
                    || fovDegrees < 20.0 || fovDegrees > 140.0
                    || aspect < 0.4 || aspect > 5.0) {
                throw new IllegalArgumentException("Invalid photo camera");
            }
        }

        private static boolean finite(double value) {
            return Double.isFinite(value);
        }
    }

    /** Normalized device coordinates and positive forward depth. */
    public record Projection(double x, double y, double depth) {}

    public record Point(double x, double y, double z) {
        public Point add(double dx, double dy, double dz) {
            return new Point(x + dx, y + dy, z + dz);
        }
    }

    public static Projection project(Camera camera, Point point) {
        double yaw = Math.toRadians(camera.yaw());
        double pitch = Math.toRadians(camera.pitch());
        double sinYaw = Math.sin(yaw);
        double cosYaw = Math.cos(yaw);
        double sinPitch = Math.sin(pitch);
        double cosPitch = Math.cos(pitch);

        // Minecraft rotation vector: yaw 0 looks toward +Z and positive pitch
        // looks down. With +Y up, screen-right is forward cross world-up;
        // consequently +X is screen-left at yaw zero.
        double fx = -sinYaw * cosPitch;
        double fy = -sinPitch;
        double fz = cosYaw * cosPitch;
        double rx = -cosYaw;
        double rz = -sinYaw;
        // up = right cross forward
        double ux = -rz * fy;
        double uy = rz * fx - rx * fz;
        double uz = rx * fy;

        double dx = point.x() - camera.x();
        double dy = point.y() - camera.y();
        double dz = point.z() - camera.z();
        double depth = dx * fx + dy * fy + dz * fz;
        if (depth <= MIN_DEPTH) return new Projection(Double.NaN, Double.NaN, depth);

        double tangent = Math.tan(Math.toRadians(camera.fovDegrees() * 0.5));
        double x = (dx * rx + dz * rz) / (depth * tangent * camera.aspect());
        double y = (dx * ux + dy * uy + dz * uz) / (depth * tangent);
        return new Projection(x, y, depth);
    }

    /**
     * Tests the actual dashed crop, not the full window. On a wide window the
     * 4:3 crop removes more horizontal NDC range; on a tall window it removes
     * more vertical range. Boundaries are inclusive, like the radius check.
     */
    public static boolean insideCrop(Camera camera, Point point) {
        Projection projection = project(camera, point);
        if (!Double.isFinite(projection.x()) || !Double.isFinite(projection.y())
                || projection.depth() <= MIN_DEPTH) return false;
        double limitX = CROP_FRACTION * Math.min(1.0, ASPECT / camera.aspect());
        double limitY = CROP_FRACTION * Math.min(1.0, camera.aspect() / ASPECT);
        return Math.abs(projection.x()) <= limitX && Math.abs(projection.y()) <= limitY;
    }

    /** Head and torso samples; a pair of boots at the edge is not a shared photo. */
    public static List<Point> upperBodySamples(Point feet, double width, double height) {
        double safeWidth = Math.max(0.6, width);
        double safeHeight = Math.max(1.0, height);
        return List.of(
                feet.add(0, safeHeight * 0.90, 0),
                feet.add(0, safeHeight * 0.68, 0),
                feet.add(-safeWidth * 0.32, safeHeight * 0.76, 0),
                feet.add(safeWidth * 0.32, safeHeight * 0.76, 0),
                feet.add(0, safeHeight * 0.50, 0));
    }
}
