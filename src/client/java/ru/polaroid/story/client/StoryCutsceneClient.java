package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;

/**
 * Short synchronized cutscene played when the landed story camera is approached.
 * Every client runs its own local player (own skin) through the same timeline:
 * walk toward the camera, kneel on one knee, pick it up, stand and turn away.
 * Server decides start/end and teleports players to the crater.
 */
public final class StoryCutsceneClient {
    private static boolean active;
    private static long startMs;
    private static int durationTicks = 220;
    private static BlockPos cameraPos;
    private static Vec3d walkStart;
    private static Vec3d walkEnd;
    private static float startYaw;
    private static float startPitch;
    private static int startSelectedSlot;
    /** Previous tick's animated targets, so the renderer interpolates instead of stepping at 20 Hz. */
    private static Vec3d lastTickPos;
    private static float lastTickYaw;
    private static float lastTickPitch;
    private static boolean hasLastTick;
    /** Keeps the viewfinder closed for a moment after the cutscene releases the mouse. */
    private static final long POST_CUTSCENE_GRACE_MS = 650L;
    private static final float WALK_START_S = 0.6f;
    private static final float WALK_DURATION_S = 3.2f;
    private static final float LEAVE_START_S = 7.6f;
    private static final float LEAVE_DURATION_S = 1.2f;
    private static final float LEAVE_DISTANCE = 0.8f;
    /** Leg cycle rate: radians of march phase per block walked. */
    private static final float WALK_PHASE_PER_BLOCK = 3.6f;
    private static final int WALK_SAMPLE_HZ = 100;
    private static final float WALK_GRAVITY = 18.0f;
    private static final float WALK_HOP_VELOCITY = 2.1f;
    /** Feet height and height above ground, sampled along the approach path. */
    private static float[] walkY;
    private static float[] walkLift;
    private static float walkDistanceXZ;

    private StoryCutsceneClient() {}

    public static void start(BlockPos pos, int duration) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;
        active = true;
        startMs = System.currentTimeMillis();
        durationTicks = Math.max(80, duration);
        cameraPos = pos.toImmutable();
        lastTickPos = null;
        hasLastTick = false;
        // Cover the whole timeline plus the post-cutscene grace, even if the end
        // packet is delayed or lost.
        PhotoClient.blockCameraOpen(durationTicks * 50L + POST_CUTSCENE_GRACE_MS);

        ClientPlayerEntity player = client.player;
        startYaw = player.getYaw();
        startPitch = player.getPitch();
        startSelectedSlot = player.getInventory().selectedSlot;
        // Close any open screen (inventory, pause, chat...) so the player cannot
        // interact with it during the cinematic.
        if (client.currentScreen != null) {
            client.setScreen(null);
        }

        Vec3d target = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        // The camera block stands on a pedestal, so the floor next to it is one
        // block below the camera block position.
        double feetY = pos.getY() - 1.0;
        Vec3d actual = player.getPos();
        Vec3d flat = new Vec3d(target.x - actual.x, 0.0, target.z - actual.z);
        double distance = Math.sqrt(flat.lengthSquared());
        // Every player walks in from their own side: the server teleports the
        // participants to opposite sides of the crater. The walk phase has a fixed
        // duration, so both arrive and touch the camera on the same frame.
        Vec3d dir;
        if (distance > 0.5 && distance < 40.0) {
            dir = flat.multiply(1.0 / distance);
            // Use the real teleport height (a spot on the crater stairs can be
            // one block higher); the walk smoothly descends to the pedestal floor.
            walkStart = new Vec3d(actual.x, actual.y, actual.z);
        } else {
            // Fallback only if the teleport has not been applied yet.
            dir = new Vec3d(0.0, 0.0, -1.0);
            walkStart = new Vec3d(target.x, feetY, target.z + 4.2);
        }
        // Stop right in front of the camera (not on top of it) so the reach
        // animation ends with the hand touching the camera body.
        walkEnd = new Vec3d(target.x - dir.x * 1.15, feetY, target.z - dir.z * 1.15);
        buildWalkCurve(client);
    }

    public static boolean isActive() {
        return active;
    }

    public static boolean shouldHideHud() {
        return active;
    }

    public static BlockPos cameraPos() {
        return cameraPos;
    }

    public static void tick(MinecraftClient client) {
        if (!active) return;
        if (client.player == null || client.world == null || cameraPos == null) {
            clear();
            return;
        }
        // Safety timeout in case server end packet/state is missed.
        if (elapsedTicks() > durationTicks + 60) {
            clear();
            return;
        }
        ClientPlayerEntity player = client.player;
        float t = elapsedTicks() / 20.0f; // seconds

        // Walk phase: 0.6s .. 3.8s. Horizontal motion is eased; vertical motion
        // follows the sampled ground curve so the walker hops off every ledge
        // (e.g. the last stair step) instead of gliding down through it.
        float localWalkSec = MathHelper.clamp(t - WALK_START_S, 0.0f, WALK_DURATION_S);
        float walkT = smooth(localWalkSec / WALK_DURATION_S);
        Vec3d flatPos = walkStart.lerp(walkEnd, walkT);
        double walkYNow = walkY != null ? sampleWalkY(localWalkSec) : flatPos.y;
        // Subtle step bob so the walk reads as footsteps instead of a slide.
        if (walkT > 0.0f && walkT < 1.0f) {
            float walkAmp = (float) Math.sin(Math.PI * walkT);
            walkYNow += Math.abs(MathHelper.sin(walkT * walkDistanceXZ * WALK_PHASE_PER_BLOCK)) * 0.03f * walkAmp;
        }
        Vec3d pos = new Vec3d(flatPos.x, walkYNow, flatPos.z);
        // After standing up (6.5s+) take a tiny step away.
        float leaveT = smooth(MathHelper.clamp((t - LEAVE_START_S) / LEAVE_DURATION_S, 0.0f, 1.0f));
        Vec3d away = walkEnd.subtract(walkStart);
        Vec3d awayFlat = new Vec3d(away.x, 0.0, away.z);
        if (awayFlat.lengthSquared() < 0.001) awayFlat = Vec3d.fromPolar(0.0f, startYaw).multiply(-1.0);
        awayFlat = awayFlat.normalize();
        pos = pos.add(awayFlat.multiply(-leaveT * LEAVE_DISTANCE));

        // Previous tick's target goes into the vanilla interpolation fields; the
        // renderer then blends prev -> current with the partial tick, so the walk
        // and turn look smooth at frame rate instead of stepping 20 times a second.
        Vec3d prevPos = hasLastTick && lastTickPos != null ? lastTickPos : pos;
        player.setVelocity(Vec3d.ZERO);
        player.prevX = prevPos.x;
        player.prevY = prevPos.y;
        player.prevZ = prevPos.z;
        player.setPosition(pos.x, pos.y, pos.z);
        // Keep the server-side copy in sync with the animated client position.
        player.lastRenderX = prevPos.x;
        player.lastRenderY = prevPos.y;
        player.lastRenderZ = prevPos.z;

        float lookAtCameraYaw = yawTo(cameraPos);
        // Turn around after standing up.
        float turnT = smooth(MathHelper.clamp((t - 7.2f) / 1.0f, 0.0f, 1.0f));
        float awayYaw = lookAtCameraYaw + 170.0f;
        float yaw = MathHelper.lerpAngleDegrees(turnT, lookAtCameraYaw, awayYaw);
        float yawBlend = smooth(MathHelper.clamp(t / 0.8f, 0.0f, 1.0f));
        yaw = MathHelper.lerpAngleDegrees(yawBlend, startYaw, yaw);
        float prevYaw = hasLastTick ? lastTickYaw : yaw;
        player.prevYaw = prevYaw;
        player.setYaw(yaw);
        player.prevBodyYaw = prevYaw;
        player.setBodyYaw(yaw);
        player.prevHeadYaw = prevYaw;
        player.setHeadYaw(yaw);

        float pitchTarget = 16.0f;
        float pitch = MathHelper.lerp(yawBlend, startPitch, pitchTarget);
        if (turnT > 0.0f) pitch = MathHelper.lerp(turnT, pitch, 2.0f);
        player.prevPitch = hasLastTick ? lastTickPitch : pitch;
        player.setPitch(pitch);

        lastTickPos = pos;
        lastTickYaw = yaw;
        lastTickPitch = pitch;
        hasLastTick = true;

        player.setSprinting(false);
        player.setSneaking(false);
        // Keep the originally selected hotbar slot for the whole cutscene.
        if (player.getInventory().selectedSlot != startSelectedSlot) {
            player.getInventory().selectedSlot = startSelectedSlot;
        }
        if (player.input != null) {
            player.input.movementForward = 0.0f;
            player.input.movementSideways = 0.0f;
            player.input.pressingForward = false;
            player.input.pressingBack = false;
            player.input.pressingLeft = false;
            player.input.pressingRight = false;
            player.input.jumping = false;
            player.input.sneaking = false;
        }
    }

    public static void freezeLocalPlayer(ClientPlayerEntity player) {
        if (!active || cameraPos == null) return;
        player.setVelocity(Vec3d.ZERO);
        player.sidewaysSpeed = 0.0f;
        player.forwardSpeed = 0.0f;
        player.setSprinting(false);
        player.setSneaking(false);
        if (player.input != null) {
            player.input.movementForward = 0.0f;
            player.input.movementSideways = 0.0f;
            player.input.pressingForward = false;
            player.input.pressingBack = false;
            player.input.pressingLeft = false;
            player.input.pressingRight = false;
            player.input.jumping = false;
            player.input.sneaking = false;
        }
    }

    public static void applyCamera(PolaroidCamera camera, float tickDelta) {
        if (!active || cameraPos == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return;

        Vec3d camTarget = new Vec3d(cameraPos.getX() + 0.5, cameraPos.getY() + 0.45, cameraPos.getZ() + 0.5);
        // Follow the player's interpolated position so the shot stays smooth at
        // frame rate while the walk itself is animated once per tick.
        Vec3d lerped = client.player.getLerpedPos(tickDelta);
        Vec3d playerPos = new Vec3d(lerped.x, lerped.y + 0.95, lerped.z);

        // Camera near the fallen photo camera, looking at the player's FACE.
        Vec3d toPlayer = playerPos.subtract(camTarget);
        Vec3d flat = new Vec3d(toPlayer.x, 0.0, toPlayer.z);
        if (flat.lengthSquared() < 0.001) flat = Vec3d.fromPolar(0.0f, startYaw);
        flat = flat.normalize();
        Vec3d side = new Vec3d(-flat.z, 0.0, flat.x);

        float t = elapsedTicks() / 20.0f;
        float intro = smooth(MathHelper.clamp(t / 1.2f, 0.0f, 1.0f));
        float kneelZoom = smooth(MathHelper.clamp((t - 3.6f) / 1.2f, 0.0f, 1.0f));
        float endPull = smooth(MathHelper.clamp((t - 8.2f) / 1.2f, 0.0f, 1.0f));

        // Place camera on the camera-item side, facing the player so his face is visible.
        double forward = MathHelper.lerp(endPull, MathHelper.lerp(kneelZoom, 1.10, 0.80), 1.60);
        double sideDist = MathHelper.lerp(intro, 0.25, 0.70);
        double height = MathHelper.lerp(endPull, MathHelper.lerp(kneelZoom, 0.35, 0.10), 0.75);

        Vec3d camPos = camTarget.add(flat.multiply(-forward)).add(side.multiply(sideDist)).add(0.0, height, 0.0);
        // Look at face/chest while kneeling.
        Vec3d lookAt = playerPos.add(0.0, MathHelper.lerp(kneelZoom, -0.05, -0.40), 0.0);
        Vec3d look = lookAt.subtract(camPos);
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float pitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(look.normalize().y, -1.0, 1.0)));
        camera.polaroid$setGroupCamera(camPos, yaw, MathHelper.clamp(pitch, -45.0f, 45.0f));
    }

    /** Pose progress: 0 none, 1 kneeling/picking up. Applied to local and remote players. */
    public static Pose poseFor(AbstractClientPlayerEntity player) {
        if (!active || cameraPos == null) return Pose.NONE;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return Pose.NONE;
        // Only animate players in the same world near this story camera.
        if (player.getWorld() != client.world) return Pose.NONE;
        if (player.squaredDistanceTo(cameraPos.getX() + 0.5, cameraPos.getY() + 0.5, cameraPos.getZ() + 0.5) > 120.0 * 120.0
                && player != client.player) {
            return Pose.NONE;
        }
        float t = elapsedTicks() / 20.0f; // seconds
        float kneel = smooth(MathHelper.clamp((t - 3.4f) / 0.7f, 0.0f, 1.0f));
        float pickup = smooth(MathHelper.clamp((t - 4.6f) / 0.6f, 0.0f, 1.0f));
        // Stand up after pickup.
        float stand = smooth(MathHelper.clamp((t - 6.2f) / 0.9f, 0.0f, 1.0f));
        float kneelAmt = kneel * (1.0f - stand);
        float pickupAmt = pickup * (1.0f - smooth(MathHelper.clamp((t - 6.0f) / 0.5f, 0.0f, 1.0f)));

        // Limb swing: full walking cycle on the approach, a lighter swing for the
        // single step back after standing up, and a small tuck while airborne.
        float walkAmt;
        float walkPhase;
        float air;
        if (t < 4.0f) {
            float localSec = MathHelper.clamp(t - WALK_START_S, 0.0f, WALK_DURATION_S);
            float walkT = smooth(localSec / WALK_DURATION_S);
            float fadeIn = smooth(MathHelper.clamp((t - 0.45f) / 0.30f, 0.0f, 1.0f));
            float fadeOut = 1.0f - smooth(MathHelper.clamp((t - 3.35f) / 0.40f, 0.0f, 1.0f));
            walkAmt = fadeIn * fadeOut;
            walkPhase = walkT * walkDistanceXZ * WALK_PHASE_PER_BLOCK;
            air = sampleWalkAir(localSec);
        } else {
            float localLeave = MathHelper.clamp((t - LEAVE_START_S) / LEAVE_DURATION_S, 0.0f, 1.0f);
            walkAmt = MathHelper.sin((float) Math.PI * localLeave) * 0.75f;
            walkPhase = smooth(localLeave) * LEAVE_DISTANCE * WALK_PHASE_PER_BLOCK;
            air = 0.0f;
        }
        return new Pose(kneelAmt > 0.001f || walkAmt > 0.001f || air > 0.001f,
                kneelAmt, pickupAmt, stand, walkAmt, walkPhase, air);
    }

    /**
     * Builds the vertical profile of the approach walk from the real blocks
     * along the path: it walks on top of each column and, whenever the next
     * column is a block lower, hops off the ledge and falls onto it.
     */
    private static void buildWalkCurve(MinecraftClient client) {
        int count = Math.round(WALK_DURATION_S * WALK_SAMPLE_HZ) + 1;
        walkY = new float[count];
        walkLift = new float[count];
        double dx = walkEnd.x - walkStart.x;
        double dz = walkEnd.z - walkStart.z;
        walkDistanceXZ = (float) Math.sqrt(dx * dx + dz * dz);
        float startFallback = (float) walkStart.y;
        float endY = (float) walkEnd.y;
        if (client.world == null || walkDistanceXZ < 0.05f) {
            for (int i = 0; i < count; i++) {
                walkY[i] = MathHelper.lerp(i / (float) (count - 1), startFallback, endY);
            }
            return;
        }

        // The teleported spot height is the real ground; trust the heightmap
        // unless it disagrees wildly (e.g. a stale chunk).
        float startGround = groundFeetY(client, walkStart.x, walkStart.z, startFallback);
        float startY = Math.abs(startGround - startFallback) <= 1.5f ? startGround : startFallback;
        float floorMin = Math.min(startY, endY);
        float[] ground = new float[count];
        for (int i = 0; i < count; i++) {
            float localSec = i / (float) WALK_SAMPLE_HZ;
            float k = smooth(MathHelper.clamp(localSec / WALK_DURATION_S, 0.0f, 1.0f));
            float g = groundFeetY(client, walkStart.x + dx * k, walkStart.z + dz * k, startGround);
            // Never lift the walker above the start level or sink below the floor.
            g = Math.min(g, startY);
            g = Math.max(g, floorMin);
            ground[i] = g;
        }
        ground[0] = startY;

        // Vertical physics: stand on the block top; stepping off a drop starts a
        // small hop (slight upward push) followed by a gravity fall to the lower block.
        float dt = 1.0f / WALK_SAMPLE_HZ;
        float y = startY;
        float vy = 0.0f;
        boolean grounded = true;
        for (int i = 0; i < count; i++) {
            float g = ground[i];
            if (grounded) {
                if (g < y - 0.55f) {
                    grounded = false;
                    vy = WALK_HOP_VELOCITY;
                } else {
                    y = g;
                }
            }
            if (!grounded) {
                vy -= WALK_GRAVITY * dt;
                y += vy * dt;
                if (y <= g) {
                    y = g;
                    vy = 0.0f;
                    grounded = true;
                }
            }
            walkY[i] = y;
            walkLift[i] = Math.max(0.0f, y - g);
        }
    }

    /** Feet height of the top motion-blocking block in the column, or a fallback. */
    private static float groundFeetY(MinecraftClient client, double x, double z, float fallback) {
        if (client.world == null) return fallback;
        int bx = MathHelper.floor(x);
        int bz = MathHelper.floor(z);
        int y = client.world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, bx, bz);
        if (y <= client.world.getBottomY() || y >= client.world.getTopY()) return fallback;
        return y;
    }

    private static float sampleWalkY(float localSec) {
        if (walkY == null || walkY.length == 0) return 0.0f;
        float idx = MathHelper.clamp(localSec * WALK_SAMPLE_HZ, 0.0f, walkY.length - 1.001f);
        int i = (int) idx;
        return MathHelper.lerp(idx - i, walkY[i], walkY[i + 1]);
    }

    /** 0 on the ground, approaching 1 while hopping/falling through the air. */
    private static float sampleWalkAir(float localSec) {
        if (walkLift == null || walkLift.length == 0) return 0.0f;
        int i = MathHelper.clamp(Math.round(localSec * WALK_SAMPLE_HZ), 0, walkLift.length - 1);
        return MathHelper.clamp(walkLift[i] / 0.12f, 0.0f, 1.0f);
    }

    public static void clear() {
        boolean wasActive = active;
        active = false;
        cameraPos = null;
        walkStart = null;
        walkEnd = null;
        lastTickPos = null;
        hasLastTick = false;
        walkY = null;
        walkLift = null;
        walkDistanceXZ = 0.0f;
        if (wasActive) {
            // The mouse release that happened during the cutscene was swallowed by
            // the input lock, so use/attack can still look "held". Drop every key's
            // state and queued presses, and keep the viewfinder closed for a short
            // grace period while the screen fades back in.
            KeyBinding.unpressAll();
            PhotoClient.blockCameraOpen(POST_CUTSCENE_GRACE_MS);
        }
    }

    private static float elapsedTicks() {
        return (System.currentTimeMillis() - startMs) / 50.0f;
    }

    private static float yawTo(BlockPos pos) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return 0.0f;
        Vec3d from = client.player.getPos();
        double dx = (pos.getX() + 0.5) - from.x;
        double dz = (pos.getZ() + 0.5) - from.z;
        if (Math.abs(dx) < 0.001 && Math.abs(dz) < 0.001) return client.player.getYaw();
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private static float smooth(float t) {
        return t * t * (3.0f - 2.0f * t);
    }

    /**
     * Pose progress for a player: kneel/pickup/stand for the interaction, plus
     * walk amplitude, march phase and airborne factor for the approach walk.
     */
    public record Pose(boolean active, float kneel, float pickup, float stand,
                       float walk, float walkPhase, float air) {
        public static final Pose NONE = new Pose(false, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
    }
}
