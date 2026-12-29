package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Client-side cinematic controls driven by server packets:
 * - smooth black screen fade in/out (overlay above HUD)
 * - camera lock at a fixed point with smooth orbit around a target
 */
public final class CutsceneCinematicClient {
    private static float fadeAlpha = 0.0f;
    private static float fadeFrom = 0.0f;
    private static float fadeTo = 0.0f;
    private static long fadeStartMs;
    private static long fadeDurationMs;

    private static boolean cameraActive;
    private static Vec3d cameraCenter = Vec3d.ZERO;
    private static double orbitRadius = 4.0;
    private static double orbitHeight = 2.0;
    private static float orbitYawStart = 0.0f;
    private static float orbitYawSpeed = 6.0f; // degrees per second
    private static float orbitPitch = -15.0f;
    private static long cameraStartMs;
    private static long cameraDurationMs;

    private CutsceneCinematicClient() {}

    public static void handlePacket(NbtCompound data) {
        String mode = data.getString("mode");
        switch (mode) {
            case "fade_in" -> startFade(fadeAlpha, 1.0f, data.getInt("duration"));
            case "fade_out" -> startFade(fadeAlpha, 0.0f, data.getInt("duration"));
            case "fade_set" -> {
                fadeAlpha = MathHelper.clamp(data.getFloat("alpha"), 0.0f, 1.0f);
                fadeFrom = fadeAlpha;
                fadeTo = fadeAlpha;
                fadeDurationMs = 0;
            }
            case "camera_orbit" -> startCameraOrbit(data);
            case "camera_clear" -> cameraActive = false;
            case "clear" -> clear();
            default -> {
                // no-op
            }
        }
    }

    private static void startFade(float from, float to, int durationTicks) {
        fadeFrom = MathHelper.clamp(from, 0.0f, 1.0f);
        fadeTo = MathHelper.clamp(to, 0.0f, 1.0f);
        fadeStartMs = System.currentTimeMillis();
        fadeDurationMs = Math.max(1, durationTicks) * 50L;
        if (durationTicks <= 0) {
            fadeAlpha = fadeTo;
            fadeDurationMs = 0;
        }
    }

    private static void startCameraOrbit(NbtCompound data) {
        cameraActive = true;
        double x = data.contains("x") ? data.getDouble("x") : 0.0;
        double y = data.contains("y") ? data.getDouble("y") : 0.0;
        double z = data.contains("z") ? data.getDouble("z") : 0.0;
        cameraCenter = new Vec3d(x, y, z);
        orbitRadius = data.contains("radius") ? data.getDouble("radius") : 4.0;
        orbitHeight = data.contains("height") ? data.getDouble("height") : 2.0;
        orbitYawStart = data.contains("yawStart") ? data.getFloat("yawStart") : 0.0f;
        orbitYawSpeed = data.contains("yawSpeed") ? data.getFloat("yawSpeed") : 6.0f;
        orbitPitch = data.contains("pitch") ? data.getFloat("pitch") : -15.0f;
        cameraStartMs = System.currentTimeMillis();
        int durationTicks = data.contains("duration") ? data.getInt("duration") : 200;
        cameraDurationMs = Math.max(1, durationTicks) * 50L;
    }

    /** Evaluated at render time so the fade is frame-smooth instead of stepping at 20 Hz. */
    private static float currentFadeAlpha() {
        if (fadeDurationMs <= 0) return fadeTo;
        float t = MathHelper.clamp((float) (System.currentTimeMillis() - fadeStartMs) / (float) fadeDurationMs, 0.0f, 1.0f);
        t = t * t * (3.0f - 2.0f * t);
        return MathHelper.lerp(t, fadeFrom, fadeTo);
    }

    public static void tick(MinecraftClient client) {
        fadeAlpha = currentFadeAlpha();

        if (cameraActive && cameraDurationMs > 0 && System.currentTimeMillis() - cameraStartMs > cameraDurationMs) {
            cameraActive = false;
        }
    }

    public static void renderOverlay(DrawContext context) {
        float alpha = currentFadeAlpha();
        if (alpha <= 0.001f) return;
        int alphaInt = MathHelper.clamp(Math.round(alpha * 255.0f), 0, 255);
        int color = (alphaInt << 24); // black with alpha
        context.fill(0, 0, context.getScaledWindowWidth(), context.getScaledWindowHeight(), color);
    }

    public static boolean shouldHideHud() {
        // hide HUD during full fade/cinematic camera to keep transition clean
        return cameraActive || currentFadeAlpha() > 0.55f;
    }

    public static boolean isCameraActive() {
        return cameraActive;
    }

    public static void applyCamera(PolaroidCamera camera) {
        if (!cameraActive) return;
        float elapsedSec = (System.currentTimeMillis() - cameraStartMs) / 1000.0f;
        float yaw = orbitYawStart + elapsedSec * orbitYawSpeed;
        double rad = Math.toRadians(yaw);
        double x = cameraCenter.x + Math.cos(rad) * orbitRadius;
        double z = cameraCenter.z + Math.sin(rad) * orbitRadius;
        double y = cameraCenter.y + orbitHeight;
        Vec3d camPos = new Vec3d(x, y, z);
        Vec3d look = cameraCenter.subtract(camPos);
        double horiz = Math.sqrt(look.x * look.x + look.z * look.z);
        float lookYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float lookPitch = (float) -Math.toDegrees(Math.atan2(look.y, horiz));
        // blend configured pitch slightly with look-at pitch for cinematic feel
        float finalPitch = MathHelper.lerp(0.35f, lookPitch, orbitPitch);
        camera.polaroid$setGroupCamera(camPos, lookYaw, MathHelper.clamp(finalPitch, -89.0f, 89.0f));
    }

    public static void clear() {
        fadeAlpha = 0.0f;
        fadeFrom = 0.0f;
        fadeTo = 0.0f;
        fadeDurationMs = 0;
        cameraActive = false;
    }
}
