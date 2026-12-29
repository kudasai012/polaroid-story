package ru.polaroid.story.client;

import net.minecraft.client.render.Camera;
import net.minecraft.util.math.Vec3d;

import java.util.Random;

public final class ScreenShakeClient {
    private static final Random RANDOM = new Random();
    private static long untilMs;
    private static float intensity;

    private ScreenShakeClient() {}

    public static void shake(float amount, int durationTicks) {
        intensity = Math.max(intensity, amount);
        untilMs = Math.max(untilMs, System.currentTimeMillis() + durationTicks * 50L);
    }

    public static void apply(PolaroidCamera camera, Vec3d currentPos, float yaw, float pitch) {
        if (System.currentTimeMillis() > untilMs || intensity <= 0.001f) {
            intensity = 0.0f;
            return;
        }
        long left = untilMs - System.currentTimeMillis();
        float fade = Math.min(1.0f, left / 250.0f);
        float amount = intensity * fade;
        double ox = (RANDOM.nextDouble() - 0.5) * 0.22 * amount;
        double oy = (RANDOM.nextDouble() - 0.5) * 0.22 * amount;
        double oz = (RANDOM.nextDouble() - 0.5) * 0.22 * amount;
        float yawJitter = (float) ((RANDOM.nextDouble() - 0.5) * 4.0 * amount);
        float pitchJitter = (float) ((RANDOM.nextDouble() - 0.5) * 3.0 * amount);
        camera.polaroid$setGroupCamera(currentPos.add(ox, oy, oz), yaw + yawJitter, pitch + pitchJitter);
    }

    public static void clear() {
        untilMs = 0;
        intensity = 0.0f;
    }
}
