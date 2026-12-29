package ru.polaroid.story.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.album.PhotoPng;
import ru.polaroid.story.network.PolaroidPackets;

import java.util.UUID;

/**
 * Client controller for the side-by-side bed hug cutscene.
 *
 * Key properties:
 *  - Players roll tightly onto their sides (78°) facing each other and hugging at waist/chest height.
 *  - Hand/camera moves on a CONSTANT-RADIUS SPHERE around the pair's faces (HAND_RADIUS = 1.02),
 *    so pressing W/S moves purely up/down WITHOUT pulling the camera further away!
 *  - Scroll wheel performs pure OPTICAL FOV ZOOM (0.5x..2.5x) with the exact same left-side
 *    ZOOM scale GUI as the normal camera — the hand never shifts while zooming!
 *  - Live sync sends (azim, elev) to the watching partner so they see the camera arm move.
 */
public final class SleepCutsceneClient {
    private static final float ROLL_START_S = 0.6f;
    private static final float ROLL_END_S = 2.5f;
    private static final float SLIDE_START_S = 0.6f;
    private static final float SLIDE_END_S = 2.5f;
    private static final float HUG_START_S = 1.4f;
    private static final float HUG_END_S = 3.5f;
    private static final float CAM_RAISE_START_S = 3.3f;
    private static final float CAM_RAISE_END_S = 4.9f;
    private static final float PHOTO_READY_S = 4.9f;

    /** Closer side-lying angle so both players look warmly face-to-face. */
    private static final float MAX_ROLL_RAD = (float) Math.toRadians(78.0);
    private static final double MAX_SLIDE = 0.235;
    private static final double BED_SURFACE_OFFSET = 0.5625;
    private static final double FEET_FROM_HEAD_BLOCK_CENTER = 1.40;
    private static final float PLAYER_SCALE = 0.9375f;
    private static final long ACCEPT_TIMEOUT_MS = 6_000L;
    private static final long HAND_SYNC_INTERVAL_MS = 70L;

    /** Fixed sphere radius for the raised hand/camera so W/S never drifts further away! */
    private static final double HAND_RADIUS = 1.02;
    private static final float DEFAULT_HAND_AZIM_DEG = 0.0f;
    private static final float DEFAULT_HAND_ELEV_DEG = 36.0f;
    private static final float MIN_HAND_AZIM_DEG = -65.0f;
    private static final float MAX_HAND_AZIM_DEG = 65.0f;
    private static final float MIN_HAND_ELEV_DEG = 18.0f;
    private static final float MAX_HAND_ELEV_DEG = 78.0f;

    /** Optical FOV zoom matching PhotoClient's zoom rail (0.5x..2.5x). */
    private static final double MIN_ZOOM = 0.5;
    private static final double MAX_ZOOM = 2.5;
    private static final double ZOOM_STEP = 0.1;

    private static boolean active;
    private static UUID playerA;
    private static UUID playerB;
    private static UUID photographer;
    private static BlockPos bedA;
    private static BlockPos bedB;
    private static Direction facing = Direction.NORTH;
    private static long startMs;

    private static boolean photoDone;
    private static long photoDoneMs;

    /** Spherical coordinates of the photographer's raised hand (constant distance from faces!). */
    private static float handAzimDeg = DEFAULT_HAND_AZIM_DEG;
    private static float handElevDeg = DEFAULT_HAND_ELEV_DEG;
    private static float targetHandAzimDeg = DEFAULT_HAND_AZIM_DEG;
    private static float targetHandElevDeg = DEFAULT_HAND_ELEV_DEG;
    private static float lastSentAzim = DEFAULT_HAND_AZIM_DEG;
    private static float lastSentElev = DEFAULT_HAND_ELEV_DEG;
    private static long lastHandSentAt;

    /** Camera aim angles controlled by mouse — synced to observer so they see identical view. */
    private static float aimYawDeg;
    private static float aimPitchDeg;
    private static float lastSentAimYaw = 0.0f;
    private static float lastSentAimPitch = 0.0f;
    private static double lastSentZoom = 1.0;

    /** Pure optical zoom factor (does NOT move the hand!). */
    private static double zoom = 1.0;

    private static boolean shutterPending;
    private static boolean captureRequested;
    private static UUID pendingCaptureId;
    private static long shutterSentAt;

    private static Vec3d cachedObserverPos;
    private static long cachedObserverAt;

    private SleepCutsceneClient() {}

    public static void start(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;
        try {
            playerA = data.getUuid("playerA");
            playerB = data.getUuid("playerB");
            photographer = data.getUuid("photographer");
            bedA = new BlockPos(data.getInt("ax"), data.getInt("ay"), data.getInt("az"));
            bedB = new BlockPos(data.getInt("bx"), data.getInt("by"), data.getInt("bz"));
            Direction parsed = Direction.byName(data.getString("facing"));
            facing = (parsed != null && parsed.getAxis().isHorizontal()) ? parsed : Direction.NORTH;
        } catch (RuntimeException exception) {
            PolaroidStoryMod.LOGGER.warn("Malformed sleep_cutscene_start packet: {}", exception.toString());
            return;
        }
        active = true;
        startMs = System.currentTimeMillis();
        photoDone = false;
        photoDoneMs = 0L;
        handAzimDeg = targetHandAzimDeg = lastSentAzim = DEFAULT_HAND_AZIM_DEG;
        handElevDeg = targetHandElevDeg = lastSentElev = DEFAULT_HAND_ELEV_DEG;
        lastHandSentAt = 0L;
        zoom = 1.0;
        aimYawDeg = 0.0f;
        aimPitchDeg = 0.0f;
        shutterPending = false;
        captureRequested = false;
        pendingCaptureId = null;
        cachedObserverPos = null;
        cachedObserverAt = 0L;

        if (client.currentScreen != null) client.setScreen(null);
        client.mouse.lockCursor();
        updateObserverCamera(client);
    }

    public static void receiveRemoteHandPose(NbtCompound data) {
        if (!active || isLocalPhotographer()) return;
        targetHandAzimDeg = MathHelper.clamp(data.getFloat("azim"), MIN_HAND_AZIM_DEG, MAX_HAND_AZIM_DEG);
        targetHandElevDeg = MathHelper.clamp(data.getFloat("elev"), MIN_HAND_ELEV_DEG, MAX_HAND_ELEV_DEG);
        // Sync camera aim angles so observer sees identical view
        if (data.contains("aimYaw")) {
            aimYawDeg = data.getFloat("aimYaw");
            aimPitchDeg = data.getFloat("aimPitch");
        }
        // Sync zoom level
        if (data.contains("zoom")) {
            zoom = MathHelper.clamp(data.getDouble("zoom"), MIN_ZOOM, MAX_ZOOM);
        }
    }

    public static void onPhotoDone() {
        if (!active) return;
        photoDone = true;
        photoDoneMs = System.currentTimeMillis();
        shutterPending = false;
        captureRequested = false;
        pendingCaptureId = null;
    }

    public static void triggerAutoShutter() {}

    public static void clear() {
        boolean wasActive = active;
        active = false;
        playerA = null;
        playerB = null;
        photographer = null;
        bedA = null;
        bedB = null;
        photoDone = false;
        photoDoneMs = 0L;
        zoom = 1.0;
        shutterPending = false;
        captureRequested = false;
        pendingCaptureId = null;
        cachedObserverPos = null;
        if (wasActive) {
            KeyBinding.unpressAll();
        }
    }

    public static void recordHeldCameraWorldPos(Vec3d pos) {}

    public static boolean isActive() { return active; }

    public static boolean isParticipant(AbstractClientPlayerEntity player) {
        if (!active || player == null) return false;
        UUID id = player.getUuid();
        return id.equals(playerA) || id.equals(playerB);
    }

    public static boolean isPhotographer(AbstractClientPlayerEntity player) {
        return active && player != null && player.getUuid().equals(photographer);
    }

    public static boolean isLocalPhotographer() {
        MinecraftClient client = MinecraftClient.getInstance();
        return active && client.player != null && client.player.getUuid().equals(photographer);
    }

    public static boolean isPhotoPhase() {
        if (!active || photoDone) return false;
        return elapsedSeconds() >= PHOTO_READY_S;
    }

    public static boolean shouldHideHud() { return active; }

    public static double zoomLevel() { return zoom; }

    /** Exact same optical FOV zoom curve as the normal camera. */
    public static double applyZoomToFov(double baseFov) {
        double clamped = MathHelper.clamp(zoom, MIN_ZOOM, MAX_ZOOM);
        double half = Math.toRadians(MathHelper.clamp(baseFov, 20.0, 140.0) * 0.5);
        return Math.toDegrees(2.0 * Math.atan(Math.tan(half) / clamped));
    }

    public static boolean onAccepted(UUID id) {
        if (!active || !shutterPending || pendingCaptureId == null || !pendingCaptureId.equals(id)) {
            return false;
        }
        captureRequested = true;
        return true;
    }

    public static boolean onRejected(UUID id) {
        if (!active || !shutterPending) return false;
        if (id != null && pendingCaptureId != null && !pendingCaptureId.equals(id)) return false;
        shutterPending = false;
        captureRequested = false;
        pendingCaptureId = null;
        return true;
    }

    public static void tick(MinecraftClient client) {
        if (!active) return;
        if (client.player == null || client.world == null || bedA == null || bedB == null) {
            clear();
            return;
        }
        long now = System.currentTimeMillis();
        if (shutterPending && !captureRequested && now - shutterSentAt > ACCEPT_TIMEOUT_MS) {
            shutterPending = false;
            pendingCaptureId = null;
            CapturePresentationClient.showStatus("Не удалось сделать снимок. Попробуйте ещё раз.", 0xFFFFD47A);
        }

        if (isLocalPhotographer() && isPhotoPhase() && !shutterPending) {
            if (client.currentScreen == null && !client.mouse.isCursorLocked() && client.isWindowFocused()) {
                client.mouse.lockCursor();
            }
            // Spherical hand movement at CONSTANT radius: W/S purely raises/lowers without drifting away!
            float step = 1.65f;
            if (client.options.forwardKey.isPressed()) handElevDeg += step;
            if (client.options.backKey.isPressed()) handElevDeg -= step;
            if (client.options.leftKey.isPressed()) handAzimDeg -= step;
            if (client.options.rightKey.isPressed()) handAzimDeg += step;
            handAzimDeg = MathHelper.clamp(handAzimDeg, MIN_HAND_AZIM_DEG, MAX_HAND_AZIM_DEG);
            handElevDeg = MathHelper.clamp(handElevDeg, MIN_HAND_ELEV_DEG, MAX_HAND_ELEV_DEG);

            boolean changed = Math.abs(handAzimDeg - lastSentAzim) > 0.6f
                    || Math.abs(handElevDeg - lastSentElev) > 0.6f
                    || Math.abs(aimYawDeg - lastSentAimYaw) > 0.3f
                    || Math.abs(aimPitchDeg - lastSentAimPitch) > 0.3f
                    || Math.abs(zoom - lastSentZoom) > 0.05;
            if (changed && now - lastHandSentAt >= HAND_SYNC_INTERVAL_MS) {
                lastSentAzim = handAzimDeg;
                lastSentElev = handElevDeg;
                lastSentAimYaw = aimYawDeg;
                lastSentAimPitch = aimPitchDeg;
                lastSentZoom = zoom;
                lastHandSentAt = now;
                NbtCompound pose = new NbtCompound();
                pose.putFloat("azim", handAzimDeg);
                pose.putFloat("elev", handElevDeg);
                pose.putFloat("aimYaw", aimYawDeg);
                pose.putFloat("aimPitch", aimPitchDeg);
                pose.putDouble("zoom", zoom);
                ClientPlayNetworking.send(PolaroidPackets.c2s("sleep_hand_pose", pose));
            }
        } else if (!isLocalPhotographer()) {
            handAzimDeg = MathHelper.lerp(0.28f, handAzimDeg, targetHandAzimDeg);
            handElevDeg = MathHelper.lerp(0.28f, handElevDeg, targetHandElevDeg);
        }

        if (now - cachedObserverAt > 350L || cachedObserverPos == null) {
            updateObserverCamera(client);
        }
    }

    public static boolean rotateCamera(ClientPlayerEntity player, double deltaX, double deltaY) {
        if (!active) return false;
        if (isLocalPhotographer() && isPhotoPhase() && !shutterPending) {
            aimYawDeg = MathHelper.clamp(aimYawDeg + (float) deltaX * 0.22f, -75.0f, 75.0f);
            aimPitchDeg = MathHelper.clamp(aimPitchDeg + (float) deltaY * 0.22f, -55.0f, 55.0f);
        }
        return true;
    }

    public static void handleMouseScroll(double vertical) {
        if (!active || !isLocalPhotographer() || !isPhotoPhase() || vertical == 0.0) return;
        // Pure optical FOV zoom — the raised hand stays locked in place!
        zoom = MathHelper.clamp(zoom + Math.signum(vertical) * ZOOM_STEP, MIN_ZOOM, MAX_ZOOM);
    }

    public static boolean handleShutterClick() {
        if (!active) return false;
        if (!isLocalPhotographer() || !isPhotoPhase() || shutterPending) return true;
        sendShutterRequest();
        return true;
    }

    private static void sendShutterRequest() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || shutterPending || photoDone) return;
        pendingCaptureId = UUID.randomUUID();
        shutterPending = true;
        shutterSentAt = System.currentTimeMillis();

        NbtCompound data = new NbtCompound();
        data.putUuid("id", pendingCaptureId);
        data.putBoolean("sleepCutscene", true);
        ClientPlayNetworking.send(PolaroidPackets.c2s("capture", data));
        client.getSoundManager().play(PositionedSoundInstance.master(
                SoundEvents.BLOCK_STONE_BUTTON_CLICK_ON, 0.9f, 1.5f));
    }

    public static void afterWorldRender(MinecraftClient client) {
        if (!active || !captureRequested || pendingCaptureId == null) return;
        captureRequested = false;
        UUID captureId = pendingCaptureId;
        try (NativeImage full = ScreenshotRecorder.takeScreenshot(client.getFramebuffer())) {
            Crop crop = cropFor(full.getWidth(), full.getHeight());
            byte[] png;
            NativeImage small = new NativeImage(PhotoPng.WIDTH, PhotoPng.HEIGHT, false);
            boolean transferred = false;
            try {
                full.resizeSubRectTo(crop.x, crop.y, crop.width, crop.height, small);
                png = small.getBytes();
                full.close();
                PhotoPng.validate(png);
                transferred = true;
                CapturePresentationClient.showCapturedPhoto(small);
            } finally {
                if (!transferred) small.close();
            }
            if (png.length > AlbumServer.MAX_IMAGE_BYTES) {
                throw new IllegalStateException("Unexpected PNG size: " + png.length);
            }
            int total = (png.length + AlbumServer.CHUNK_SIZE - 1) / AlbumServer.CHUNK_SIZE;
            for (int index = 0; index < total; index++) {
                int start = index * AlbumServer.CHUNK_SIZE;
                int length = Math.min(AlbumServer.CHUNK_SIZE, png.length - start);
                byte[] chunk = new byte[length];
                System.arraycopy(png, start, chunk, 0, length);
                NbtCompound part = new NbtCompound();
                part.putUuid("id", captureId);
                part.putInt("index", index);
                part.putInt("total", total);
                part.putByteArray("bytes", chunk);
                ClientPlayNetworking.send(PolaroidPackets.c2s("chunk", part));
            }
            photoDone = true;
            photoDoneMs = System.currentTimeMillis();
            shutterPending = false;
            pendingCaptureId = null;
            client.getSoundManager().play(PositionedSoundInstance.master(
                    SoundEvents.BLOCK_DISPENSER_LAUNCH, 0.7f, 1.4f));
        } catch (Exception exception) {
            PolaroidStoryMod.LOGGER.error("Could not capture sleep cutscene photo", exception);
            shutterPending = false;
            pendingCaptureId = null;
            CapturePresentationClient.showStatus("Не удалось сохранить фото сна", 0xFFFF6B5E);
        }
    }

    /** Exact horizontal lying-on-side body transform — turned warmly face-to-face (78°). */
    public static BodyTransform computeBodyTransform(AbstractClientPlayerEntity player) {
        if (!isParticipant(player) || bedA == null || bedB == null) return null;
        boolean isA = player.getUuid().equals(playerA);
        BlockPos myBed = isA ? bedA : bedB;
        BlockPos otherBed = isA ? bedB : bedA;

        Vec3d headDir = new Vec3d(facing.getOffsetX(), 0.0, facing.getOffsetZ());
        Vec3d toPartner = new Vec3d(
                otherBed.getX() - myBed.getX(),
                0.0,
                otherBed.getZ() - myBed.getZ()
        ).normalize();
        Vec3d up = new Vec3d(0.0, 1.0, 0.0);

        float t = elapsedSeconds();
        float roll = smooth(clamp01((t - ROLL_START_S) / (ROLL_END_S - ROLL_START_S)));
        float slideProgress = smooth(clamp01((t - SLIDE_START_S) / (SLIDE_END_S - SLIDE_START_S)));

        float breath = MathHelper.sin(t * 1.45f + (isA ? 0.0f : 0.9f)) * 0.008f;
        float rollAngle = roll * MAX_ROLL_RAD + breath * roll * 1.2f;

        Vec3d axisHead = headDir;
        Vec3d axisFace = up.multiply(Math.cos(rollAngle)).add(toPartner.multiply(Math.sin(rollAngle))).normalize();
        Vec3d axisBack = axisFace.negate();
        Vec3d axisRight = axisHead.crossProduct(axisBack).normalize();
        boolean rightIsUpper = axisRight.y > 0.0;

        Matrix3f basis = new Matrix3f(
                (float) axisRight.x, (float) axisRight.y, (float) axisRight.z,
                (float) axisHead.x,  (float) axisHead.y,  (float) axisHead.z,
                (float) axisBack.x,  (float) axisBack.y,  (float) axisBack.z
        );
        Quaternionf quaternion = new Quaternionf().setFromNormalized(basis);

        double bedSurfaceY = myBed.getY() + BED_SURFACE_OFFSET;
        double liftY = MathHelper.lerp(roll, 0.14, 0.37) + breath;
        double slide = slideProgress * MAX_SLIDE;

        Vec3d targetFeet = new Vec3d(
                myBed.getX() + 0.5,
                bedSurfaceY + liftY,
                myBed.getZ() + 0.5
        ).subtract(headDir.multiply(FEET_FROM_HEAD_BLOCK_CENTER)).add(toPartner.multiply(slide));

        return new BodyTransform(targetFeet, quaternion, rightIsUpper, roll);
    }

    /** World position of the raised hand on a CONSTANT-RADIUS sphere around the faces. */
    public static Vec3d currentHandTargetWorld(MinecraftClient client) {
        Vec3d focus = pairFocusPoint();
        Vec3d headDir = new Vec3d(facing.getOffsetX(), 0.0, facing.getOffsetZ());
        Vec3d footDir = headDir.negate();
        Vec3d screenRight = headDir.crossProduct(new Vec3d(0.0, 1.0, 0.0)).normalize();

        double azim = Math.toRadians(handAzimDeg);
        double elev = Math.toRadians(handElevDeg);
        double horiz = HAND_RADIUS * Math.cos(elev);
        double up = HAND_RADIUS * Math.sin(elev);

        Vec3d desired = focus
                .add(footDir.multiply(Math.cos(azim) * horiz))
                .add(screenRight.multiply(Math.sin(azim) * horiz))
                .add(0.0, up, 0.0);
        return clampToRoom(client, focus, desired);
    }

    private static Matrix4f buildBodyMatrix(BodyTransform body) {
        Matrix4f m = new Matrix4f();
        m.translate((float) body.targetFeetWorld().x,
                (float) body.targetFeetWorld().y,
                (float) body.targetFeetWorld().z);
        m.rotate(body.rotation());
        m.scale(-1.0f, -1.0f, 1.0f);
        m.scale(PLAYER_SCALE, PLAYER_SCALE, PLAYER_SCALE);
        m.translate(0.0f, -1.501f, 0.0f);
        return m;
    }

    private static float[] solveHeadAngles(Matrix4f bodyMatrix, Vec3d worldTarget) {
        Matrix4f inv = new Matrix4f(bodyMatrix).invert();
        Vector3f local = inv.transformPosition(
                new Vector3f((float) worldTarget.x, (float) worldTarget.y, (float) worldTarget.z)).normalize();
        float yaw = (float) Math.atan2(-local.x, -local.z);
        float pitch = (float) Math.asin(MathHelper.clamp(local.y, -1.0f, 1.0f));
        return new float[]{
                MathHelper.clamp(yaw, -1.25f, 1.25f),
                MathHelper.clamp(pitch, -0.55f, 1.25f)
        };
    }

    private static float[] solveArmAngles(Matrix4f bodyMatrix, float pivotX, float pivotY, float pivotZ, Vec3d worldTarget) {
        Matrix4f shoulder = new Matrix4f(bodyMatrix).translate(pivotX / 16.0f, pivotY / 16.0f, pivotZ / 16.0f);
        Matrix4f inv = new Matrix4f(shoulder).invert();
        Vector3f dir = inv.transformPosition(
                new Vector3f((float) worldTarget.x, (float) worldTarget.y, (float) worldTarget.z)).normalize();
        float horiz = (float) Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float pitch = -(float) Math.atan2(horiz, dir.y);
        float yaw = (float) Math.atan2(-dir.x, -dir.z);
        return new float[]{pitch, yaw};
    }

    public static void applyPlayerPose(AbstractClientPlayerEntity player, PlayerEntityModel<?> model) {
        BodyTransform transform = computeBodyTransform(player);
        if (transform == null) return;

        // Fully reset all pivots to prevent sneak/crouch animation from affecting pose
        model.head.setPivot(0.0f, 0.0f, 0.0f);
        model.body.setPivot(0.0f, 0.0f, 0.0f);
        model.rightArm.setPivot(-5.0f, 2.0f, 0.0f);
        model.leftArm.setPivot(5.0f, 2.0f, 0.0f);
        model.rightLeg.setPivot(-1.9f, 12.0f, 0.0f);
        model.leftLeg.setPivot(1.9f, 12.0f, 0.0f);
        model.hat.setPivot(0.0f, 0.0f, 0.0f);
        model.jacket.setPivot(0.0f, 0.0f, 0.0f);
        model.rightSleeve.setPivot(-5.0f, 2.0f, 0.0f);
        model.leftSleeve.setPivot(5.0f, 2.0f, 0.0f);
        model.rightPants.setPivot(-1.9f, 12.0f, 0.0f);
        model.leftPants.setPivot(1.9f, 12.0f, 0.0f);

        float t = elapsedSeconds();
        float hug = smooth(clamp01((t - HUG_START_S) / (HUG_END_S - HUG_START_S)));
        float camRaise = cameraRaiseProgress();
        boolean isPhoto = isPhotographer(player);
        boolean rightIsUpper = transform.rightIsUpper();

        float legRelax = transform.roll();
        float subtleShift = isPhoto ? 0.06f : -0.04f;
        model.rightLeg.pitch = lerp(0.0f, 0.12f + subtleShift, legRelax);
        model.leftLeg.pitch = lerp(0.0f, 0.05f - subtleShift, legRelax);
        model.rightLeg.yaw = 0.0f;
        model.leftLeg.yaw = 0.0f;
        model.rightLeg.roll = lerp(0.0f, 0.03f, legRelax);
        model.leftLeg.roll = lerp(0.0f, -0.03f, legRelax);

        model.body.pitch = lerp(0.0f, 0.04f, hug);
        model.body.yaw = 0.0f;
        model.body.roll = 0.0f;

        // Warm hug lower around chest/waist/belly so both faces remain cleanly visible.
        float lowerHugPitch = -1.04f;
        float lowerHugYaw = rightIsUpper ? 0.26f : -0.26f;
        float lowerHugRoll = rightIsUpper ? 0.12f : -0.12f;

        float upperHugPitch = -1.14f;
        float upperHugYaw = rightIsUpper ? -0.38f : 0.38f;
        float upperHugRoll = rightIsUpper ? 0.14f : -0.14f;

        MinecraftClient client = MinecraftClient.getInstance();
        Matrix4f bodyMatrix = buildBodyMatrix(transform);
        Vec3d camTarget = currentHandTargetWorld(client);

        if (rightIsUpper) {
            model.leftArm.pitch = lerp(0.0f, lowerHugPitch, hug);
            model.leftArm.yaw = lerp(0.0f, lowerHugYaw, hug);
            model.leftArm.roll = lerp(0.0f, lowerHugRoll, hug);

            float armPitch = lerp(0.0f, upperHugPitch, hug);
            float armYaw = lerp(0.0f, upperHugYaw, hug);
            float armRoll = lerp(0.0f, upperHugRoll, hug);
            if (isPhoto && camRaise > 0.001f) {
                float[] ik = solveArmAngles(bodyMatrix, -5.0f, 2.0f, 0.0f, camTarget);
                armPitch = lerp(armPitch, ik[0], camRaise);
                armYaw = lerp(armYaw, ik[1], camRaise);
                armRoll = lerp(armRoll, 0.0f, camRaise);
            }
            model.rightArm.pitch = armPitch;
            model.rightArm.yaw = armYaw;
            model.rightArm.roll = armRoll;
        } else {
            model.rightArm.pitch = lerp(0.0f, lowerHugPitch, hug);
            model.rightArm.yaw = lerp(0.0f, lowerHugYaw, hug);
            model.rightArm.roll = lerp(0.0f, lowerHugRoll, hug);

            float armPitch = lerp(0.0f, upperHugPitch, hug);
            float armYaw = lerp(0.0f, upperHugYaw, hug);
            float armRoll = lerp(0.0f, upperHugRoll, hug);
            if (isPhoto && camRaise > 0.001f) {
                float[] ik = solveArmAngles(bodyMatrix, 5.0f, 2.0f, 0.0f, camTarget);
                armPitch = lerp(armPitch, ik[0], camRaise);
                armYaw = lerp(armYaw, ik[1], camRaise);
                armRoll = lerp(armRoll, 0.0f, camRaise);
            }
            model.leftArm.pitch = armPitch;
            model.leftArm.yaw = armYaw;
            model.leftArm.roll = armRoll;
        }

        if (camRaise > 0.001f) {
            float[] headIk = solveHeadAngles(bodyMatrix, camTarget);
            model.head.yaw = lerp(0.0f, headIk[0], camRaise);
            model.head.pitch = lerp(lerp(0.0f, 0.06f, hug), headIk[1], camRaise);
            model.head.roll = 0.0f;
        } else {
            model.head.yaw = 0.0f;
            model.head.pitch = lerp(0.0f, 0.06f, hug);
            model.head.roll = 0.0f;
        }

        model.hat.copyTransform(model.head);
        model.jacket.copyTransform(model.body);
        model.leftSleeve.copyTransform(model.leftArm);
        model.rightSleeve.copyTransform(model.rightArm);
        model.leftPants.copyTransform(model.leftLeg);
        model.rightPants.copyTransform(model.rightLeg);
    }

    public static float cameraRaiseProgress() {
        if (!active) return 0.0f;
        float t = elapsedSeconds();
        float raise = smooth(clamp01((t - CAM_RAISE_START_S) / (CAM_RAISE_END_S - CAM_RAISE_START_S)));
        if (!photoDone) return raise;
        float postSec = (System.currentTimeMillis() - photoDoneMs) / 1000.0f;
        float lower = smooth(clamp01((postSec - 1.1f) / 1.1f));
        return raise * (1.0f - lower);
    }

    public static Vec3d pairFocusPoint() {
        if (bedA == null || bedB == null) return Vec3d.ZERO;
        Vec3d headDir = new Vec3d(facing.getOffsetX(), 0.0, facing.getOffsetZ());
        double midX = (bedA.getX() + bedB.getX()) * 0.5 + 0.5;
        double midZ = (bedA.getZ() + bedB.getZ()) * 0.5 + 0.5;
        double bedSurfaceY = bedA.getY() + BED_SURFACE_OFFSET;
        return new Vec3d(midX, bedSurfaceY + 0.36, midZ).add(headDir.multiply(0.18));
    }

    public static void applyCamera(PolaroidCamera camera, float tickDelta) {
        if (!active || bedA == null || bedB == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null || client.player == null) return;

        Vec3d focus = pairFocusPoint();
        Vec3d observerPos = cachedObserverPos != null ? cachedObserverPos : computeFallbackObserverPos(focus);

        float t = elapsedSeconds();
        float camBlend = smooth(clamp01((t - 4.0f) / 0.9f));
        if (photoDone) {
            float postSec = (System.currentTimeMillis() - photoDoneMs) / 1000.0f;
            float backToRoom = smooth(clamp01((postSec - 1.0f) / 1.1f));
            camBlend *= (1.0f - backToRoom);
        }

        if (camBlend > 0.001f) {
            // Both photographer and observer see from the camera position (hand)
            Vec3d handCam = currentHandTargetWorld(client);
            Vec3d camPos = observerPos.lerp(handCam, camBlend);
            Vec3d look = focus.subtract(camPos);
            double horiz = Math.sqrt(look.x * look.x + look.z * look.z);
            float baseYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
            float basePitch = (float) -Math.toDegrees(Math.atan2(look.y, horiz));
            
            // Both use the same aim angles (synced from photographer to observer)
            float yaw = baseYaw + aimYawDeg * camBlend;
            float pitch = MathHelper.clamp(basePitch + aimPitchDeg * camBlend, -88.0f, 88.0f);
            
            camera.polaroid$setGroupCamera(camPos, yaw, pitch);
            return;
        }

        // Before camera raise phase — both see from observer position
        Vec3d footDir = new Vec3d(-facing.getOffsetX(), 0.0, -facing.getOffsetZ());
        Vec3d sideDir = new Vec3d(-footDir.z, 0.0, footDir.x);
        double gentleDrift = Math.sin(t * 0.42) * 0.06;
        Vec3d camPos = clampToRoom(client, focus, observerPos.add(sideDir.multiply(gentleDrift)));
        Vec3d look = focus.subtract(camPos);
        double horiz = Math.sqrt(look.x * look.x + look.z * look.z);
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(look.y, horiz));
        camera.polaroid$setGroupCamera(camPos, yaw, MathHelper.clamp(pitch, -85.0f, 85.0f));
    }

    private static void updateObserverCamera(MinecraftClient client) {
        if (client.world == null || bedA == null || bedB == null) return;
        cachedObserverAt = System.currentTimeMillis();
        Vec3d focus = pairFocusPoint();
        Vec3d footDir = new Vec3d(-facing.getOffsetX(), 0.0, -facing.getOffsetZ());
        Vec3d sideDir = new Vec3d(-footDir.z, 0.0, footDir.x);

        Vec3d[] offsets = {
                footDir.multiply(2.15).add(0.0, 1.15, 0.0),
                footDir.multiply(2.05).add(sideDir.multiply(0.85)).add(0.0, 1.10, 0.0),
                footDir.multiply(2.05).add(sideDir.multiply(-0.85)).add(0.0, 1.10, 0.0),
                footDir.multiply(1.80).add(0.0, 1.35, 0.0),
                footDir.multiply(1.60).add(sideDir.multiply(0.75)).add(0.0, 1.05, 0.0),
                footDir.multiply(1.60).add(sideDir.multiply(-0.75)).add(0.0, 1.05, 0.0),
                sideDir.multiply(2.05).add(footDir.multiply(0.9)).add(0.0, 1.15, 0.0),
                sideDir.multiply(-2.05).add(footDir.multiply(0.9)).add(0.0, 1.15, 0.0),
                new Vec3d(0.0, 1.80, 0.0).add(footDir.multiply(0.75))
        };

        Vec3d best = null;
        double bestScore = -1e9;
        for (int i = 0; i < offsets.length; i++) {
            Vec3d candidate = clampToRoom(client, focus, focus.add(offsets[i]));
            double dist = candidate.distanceTo(focus);
            double score = -Math.abs(dist - 2.15) * 1.4 - i * 0.08;
            if (dist < 1.10) score -= 5.0;
            if (candidate.y < focus.y + 0.35) score -= 2.0;
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        cachedObserverPos = best != null ? best : computeFallbackObserverPos(focus);
    }

    private static Vec3d computeFallbackObserverPos(Vec3d focus) {
        Vec3d footDir = new Vec3d(-facing.getOffsetX(), 0.0, -facing.getOffsetZ());
        return focus.add(footDir.multiply(1.85)).add(0.0, 1.10, 0.0);
    }

    private static Vec3d clampToRoom(MinecraftClient client, Vec3d focus, Vec3d desired) {
        if (client.world == null || client.player == null) return desired;
        Vec3d dir = desired.subtract(focus);
        double len = dir.length();
        if (len < 0.05) return desired;
        BlockHitResult hit = client.world.raycast(new RaycastContext(
                focus, desired, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, client.player));
        if (hit.getType() == HitResult.Type.MISS) return desired;
        double safeDist = Math.max(0.45, hit.getPos().distanceTo(focus) - 0.25);
        return focus.add(dir.multiply(safeDist / len));
    }

    /** Viewfinder overlay + identical left-side ZOOM scale GUI from the normal camera. */
    public static void renderOverlay(DrawContext context) {
        if (!active || !isPhotoPhase()) return;
        MinecraftClient client = MinecraftClient.getInstance();
        int width = client.getWindow().getScaledWidth();
        int height = client.getWindow().getScaledHeight();

        if (isLocalPhotographer()) {
            // Photographer: full viewfinder with frame, zoom scale, controls
            Crop frame = cropFor(width, height);
            int right = frame.x + frame.width;
            int bottom = frame.y + frame.height;

            context.fill(0, 0, width, frame.y, 0x26000000);
            context.fill(0, bottom, width, height, 0x26000000);
            context.fill(0, frame.y, frame.x, bottom, 0x26000000);
            context.fill(right, frame.y, width, bottom, 0x26000000);
            drawDashedRect(context, frame.x, frame.y, right, bottom, 4, 0xFF101010);
            drawDashedRect(context, frame.x, frame.y, right, bottom, 2, 0xFFF7F7F7);

            drawZoomScale(context, frame);

            int titleY = frame.y >= 16 ? frame.y - 12 : frame.y + 8;
            String prompt = shutterPending
                    ? "Сохраняем момент…"
                    : "WASD — рука  •  Колёсико — зум  •  Мышь — наклон  •  ЛКМ — фото";
            context.drawCenteredTextWithShadow(client.textRenderer, prompt, width / 2, titleY,
                    shutterPending ? 0xFFFFD47A : 0xFFFFFFFF);
        } else {
            // Non-photographer: simplified camera-style overlay (watching only, no controls)
            int margin = 40;
            context.fill(0, 0, width, margin, 0x40000000);
            context.fill(0, height - margin, width, height, 0x40000000);
            context.fill(0, margin, margin, height - margin, 0x40000000);
            context.fill(width - margin, margin, width, height - margin, 0x40000000);

            // Corner brackets
            int bl = 20;
            int bx1 = margin;
            int by1 = margin;
            int bx2 = width - margin;
            int by2 = height - margin;
            int bracketColor = 0xAAFFD47A;
            context.fill(bx1, by1, bx1 + bl, by1 + 2, bracketColor);
            context.fill(bx1, by1, bx1 + 2, by1 + bl, bracketColor);
            context.fill(bx2 - bl, by1, bx2, by1 + 2, bracketColor);
            context.fill(bx2 - 2, by1, bx2, by1 + bl, bracketColor);
            context.fill(bx1, by2 - 2, bx1 + bl, by2, bracketColor);
            context.fill(bx1, by2 - bl, bx1 + 2, by2, bracketColor);
            context.fill(bx2 - bl, by2 - 2, bx2, by2, bracketColor);
            context.fill(bx2 - 2, by2 - bl, bx2, by2, bracketColor);

            // Center crosshair
            int cx = width / 2;
            int cy = height / 2;
            context.fill(cx - 6, cy, cx + 6, cy + 1, 0x80FFD47A);
            context.fill(cx, cy - 6, cx + 1, cy + 6, 0x80FFD47A);

            // Label
            String label = "НАБЛЮДАТЕЛЬ";
            context.drawCenteredTextWithShadow(client.textRenderer, label, width / 2, margin / 2 - 4, 0xFFFFD47A);
        }
    }

    /** Identical vertical ZOOM scale rail as PhotoClient.drawZoomScale(). */
    private static void drawZoomScale(DrawContext context, Crop frame) {
        MinecraftClient client = MinecraftClient.getInstance();
        int railWidth = 58;
        int railHeight = Math.min(242, Math.max(188, frame.height / 2));
        railHeight = Math.min(railHeight, client.getWindow().getScaledHeight() - 16);
        int x = Math.max(4, frame.x - railWidth - 12);
        int y = Math.max(8, Math.min(client.getWindow().getScaledHeight() - railHeight - 8,
                frame.y + (frame.height - railHeight) / 2));
        context.fill(x + 3, y + 4, x + railWidth + 3, y + railHeight + 4, 0x50000000);
        context.fill(x, y, x + railWidth, y + railHeight, 0xDD201915);
        context.fill(x + 2, y + 2, x + railWidth - 2, y + railHeight - 2, 0xFF493529);
        context.fill(x + 4, y + 4, x + railWidth - 4, y + railHeight - 4, 0xFF30251F);
        context.drawCenteredTextWithShadow(client.textRenderer, "ZOOM", x + railWidth / 2, y + 7, 0xFFFFE5A1);
        String current = String.format(java.util.Locale.ROOT, "%.1fx", zoom);
        context.drawCenteredTextWithShadow(client.textRenderer, current, x + railWidth / 2, y + 19, 0xFFFFD47A);
        int trackTop = y + 42;
        int trackBottom = y + railHeight - 18;
        int trackX = x + railWidth - 13;
        context.fill(trackX - 1, trackTop, trackX + 1, trackBottom + 1, 0xFF8B7964);
        for (int i = 0; i <= 20; i++) {
            double value = 0.5 + i * 0.1;
            int markY = trackBottom - (int) Math.round((value - 0.5) / 2.0 * (trackBottom - trackTop));
            boolean major = i % 5 == 0;
            int length = major ? 13 : 5;
            int color = value <= zoom + 0.001 ? 0xFFFFD47A : 0xFF9D8B74;
            context.fill(trackX - length, markY, trackX, markY + (major ? 2 : 1), color);
            if (major) {
                String label = String.format(java.util.Locale.ROOT, "%.1fx", value);
                int labelWidth = client.textRenderer.getWidth(label);
                context.drawTextWithShadow(client.textRenderer, label,
                        trackX - length - labelWidth - 3, markY - 4, 0xFFFFF7E8);
            }
        }
        int cursorY = trackBottom - (int) Math.round((zoom - 0.5) / 2.0 * (trackBottom - trackTop));
        context.fill(x + 7, cursorY - 2, trackX + 1, cursorY + 2, 0xFF201915);
        context.fill(x + 8, cursorY - 1, trackX, cursorY + 1, 0xFFFFE5A1);
    }

    private static void drawDashedRect(DrawContext context, int x1, int y1, int x2, int y2, int thickness, int color) {
        dashedLine(context, x1, y1, x2, y1, thickness, color);
        dashedLine(context, x1, y2, x2, y2, thickness, color);
        dashedLine(context, x1, y1, x1, y2, thickness, color);
        dashedLine(context, x2, y1, x2, y2, thickness, color);
    }

    private static void dashedLine(DrawContext context, int x1, int y1, int x2, int y2, int thickness, int color) {
        boolean horizontal = y1 == y2;
        int length = horizontal ? x2 - x1 : y2 - y1;
        for (int offset = 0; offset < length; offset += 14) {
            int end = Math.min(length, offset + 8);
            if (horizontal) context.fill(x1 + offset, y1, x1 + end, y1 + thickness, color);
            else context.fill(x1, y1 + offset, x1 + thickness, y1 + end, color);
        }
    }

    private static Crop cropFor(int width, int height) {
        int maxWidth = width;
        int maxHeight = width * 3 / 4;
        if (maxHeight > height) {
            maxHeight = height;
            maxWidth = height * 4 / 3;
        }
        int cropWidth = Math.max(16, maxWidth * 84 / 100);
        int cropHeight = cropWidth * 3 / 4;
        int limitedHeight = Math.max(12, maxHeight * 84 / 100);
        if (cropHeight > limitedHeight) {
            cropHeight = limitedHeight;
            cropWidth = cropHeight * 4 / 3;
        }
        return new Crop((width - cropWidth) / 2, (height - cropHeight) / 2, cropWidth, cropHeight);
    }

    private static float elapsedSeconds() {
        return Math.max(0.0f, (System.currentTimeMillis() - startMs) / 1000.0f);
    }

    private static float clamp01(float v) { return MathHelper.clamp(v, 0.0f, 1.0f); }
    private static float smooth(float t) { return t * t * (3.0f - 2.0f * t); }
    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    public record BodyTransform(Vec3d targetFeetWorld, Quaternionf rotation, boolean rightIsUpper, float roll) {}
    private record Crop(int x, int y, int width, int height) {}
}
