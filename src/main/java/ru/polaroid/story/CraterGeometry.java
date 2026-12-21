package ru.polaroid.story;

/**
 * Detailed, terraced impact-crater profile: an irregular lobed bowl with a
 * flat-ish deepest floor, stepped terraces, a broken raised lip that never
 * overlaps the excavated bowl, and sparse ejecta clods with a few radial rays.
 */
public final class CraterGeometry {
    public static final int BOWL_RADIUS = 10;
    public static final int RIM_RADIUS = 12;
    /** Furthest block from the centre that may still receive ejecta. */
    public static final int DEBRIS_RADIUS = RIM_RADIUS + 3;
    public static final int MAX_DEPTH = 5;

    private CraterGeometry() {}

    /**
     * Depth of the carved bowl at (dx, dz): 0 outside the irregular outline,
     * MAX_DEPTH on the central floor, with terraced shelves in between.
     */
    public static int bowlDepth(int dx, int dz, long seed) {
        if (dx == 0 && dz == 0) return MAX_DEPTH;
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius > BOWL_RADIUS) return 0;

        double angle = Math.atan2(dz, dx);
        // Lobed, uneven crater outline (never wider than BOWL_RADIUS).
        double outline = 0.92
                + 0.055 * Math.sin(3.0 * angle + phase(seed, 1))
                + 0.035 * Math.sin(5.0 * angle + phase(seed, 2))
                + 0.020 * Math.sin(8.0 * angle + phase(seed, 3));
        double effectiveRadius = BOWL_RADIUS * clamp01(outline, 0.80, 1.0);
        if (radius >= effectiveRadius) return 0;

        // Normalised radius plus low-frequency wobble so the terrace edges are
        // ragged rather than clean concentric circles.
        double normalized = radius / effectiveRadius;
        double wobble = 0.055 * Math.sin(dx * 0.82 + phase(seed, 4))
                * Math.cos(dz * 0.74 + phase(seed, 5));
        double t = Math.max(0.0, normalized + wobble);

        // Five shelves of roughly equal width: 5 in the middle down to 1 at the lip.
        int depth = MAX_DEPTH - (int) Math.floor(t / 0.20);
        return Math.max(0, Math.min(MAX_DEPTH, depth));
    }

    /** Thick enough to form a watertight digital ring around the carved area. */
    public static boolean isSealRingBlock(int dx, int dz) {
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        return radius >= 8.4 && radius <= 10.2;
    }

    /**
     * Raised lip around the crater. It is only placed where the bowl did not
     * excavate ({@link #bowlDepth} == 0), so rim blocks always rest on terrain.
     * Returns 0..2: gaps/breaches, a one-block lip, and scattered two-block crests.
     */
    public static int rimHeight(int dx, int dz, long seed) {
        if (dx == 0 && dz == 0) return 0;
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius < 8.0 || radius > RIM_RADIUS) return 0;
        if (bowlDepth(dx, dz, seed) > 0) return 0;

        double angle = Math.atan2(dz, dx);
        // Some sectors are blown out into breaches; others pile up into crests.
        double sector = 1.6 * Math.sin(3.0 * angle + phase(seed, 6))
                + 1.1 * Math.sin(5.0 * angle + phase(seed, 7));
        if (sector < -0.95) return 0;

        // The lip meanders inward/outward around the rim.
        double lipRadius = 10.0 + 0.9 * Math.sin(2.0 * angle + phase(seed, 8))
                + 0.5 * Math.sin(4.0 * angle + phase(seed, 9));
        double radial = 1.0 - Math.abs(radius - (lipRadius + 0.6)) / 1.7;
        if (radial <= 0.0) return 0;

        boolean crest = sector > 0.85 && radial > 0.35;
        return crest ? 2 : 1;
    }

    /**
     * Sparse single-block ejecta outside the lip, denser along a handful of
     * radial rays thrown out by the impact.
     */
    public static int debrisHeight(int dx, int dz, long seed) {
        if (dx == 0 && dz == 0) return 0;
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius < 8.0 || radius > DEBRIS_RADIUS) return 0;
        if (bowlDepth(dx, dz, seed) > 0 || rimHeight(dx, dz, seed) > 0) return 0;

        double angle = Math.atan2(dz, dx);
        double rayStrength = 0.0;
        for (int ray = 0; ray < 5; ray++) {
            double rayAngle = phase(seed, 20 + ray);
            double delta = Math.atan2(Math.sin(angle - rayAngle), Math.cos(angle - rayAngle));
            double width = 0.11 + 0.025 * ray;
            rayStrength = Math.max(rayStrength, 1.0 - Math.abs(delta) / width);
        }
        // Rays thin out with distance and are broken into separate clods.
        double fade = 1.0 - (radius - 8.0) / (DEBRIS_RADIUS - 8.0 + 3.0);
        if (rayStrength * fade > 0.45
                && noise(dx, dz, seed ^ 0x3C6EF372FE94F82BL, 2) == 0) {
            return 1;
        }
        return noise(dx, dz, seed ^ 0xBB67AE8584CAA73BL, 8) == 0 ? 1 : 0;
    }

    private static double phase(long seed, int salt) {
        long value = seed * 0x9E3779B97F4A7C15L + salt * 0xBF58476D1CE4E5B9L;
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (double) (value >>> 11) * 0x1.0p-53 * Math.PI * 2.0;
    }

    private static int noise(int x, int z, long seed, int bound) {
        long value = seed ^ ((long) x * 0x9E3779B97F4A7C15L) ^ ((long) z * 0xC2B2AE3D27D4EB4FL);
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (int) Math.floorMod(value, bound);
    }

    private static double clamp01(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
