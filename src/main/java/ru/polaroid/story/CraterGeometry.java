package ru.polaroid.story;

/** Smooth, broadly terraced profile for the story camera's impact crater. */
public final class CraterGeometry {
    public static final int BOWL_RADIUS = 10;
    public static final int RIM_RADIUS = 12;
    public static final int MAX_DEPTH = 5;

    private CraterGeometry() {}

    public static int bowlDepth(int dx, int dz, long seed) {
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius > BOWL_RADIUS) return 0;
        // Smooth profile means larger, even terraces instead of sharp, spiky holes.
        double normalized = Math.max(0.0, 1.0 - radius / (BOWL_RADIUS + 0.35));
        double eased = normalized * normalized * (3.0 - 2.0 * normalized);
        int depth = (int) Math.round(MAX_DEPTH * eased);
        // Only perturb the outermost step, keeping the bowl symmetric and smooth.
        if (radius > 4.4 && radius <= BOWL_RADIUS && noise(dx, dz, seed, 5) == 0) {
            depth = Math.max(0, depth - 1);
        }
        return clamp(depth, 0, MAX_DEPTH);
    }

    /** Thick enough to form a watertight digital ring around the carved area. */
    public static boolean isSealRingBlock(int dx, int dz) {
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        return radius >= 8.4 && radius <= 10.2;
    }

    /** A continuous, softly irregular raised wave around the crater lip. */
    public static int rimHeight(int dx, int dz, long seed) {
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius < 5.2 || radius > RIM_RADIUS) return 0;
        int variation = noise(dx, dz, seed ^ 0x6A09E667F3BCC909L, 7);
        // The whole ring rises one block; scattered crests form a second low wave.
        boolean crest = radius > 5.7 && radius < 7.5 && variation <= 2;
        return crest ? 2 : 1;
    }

    /** Scattered single-block ejecta beyond the continuous lip. */
    public static int debrisHeight(int dx, int dz, long seed) {
        double radius = Math.sqrt((double) dx * dx + (double) dz * dz);
        if (radius < 7.0 || radius > RIM_RADIUS + 1.5) return 0;
        return noise(dx, dz, seed ^ 0xBB67AE8584CAA73BL, 8) == 0 ? 1 : 0;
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
