package ru.polaroid.story;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.BedBlock;
import net.minecraft.block.BlockState;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.GameRules;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.network.PolaroidPackets;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Coordinates the side-by-side bed hug cutscene and deferred night skip.
 * Triggers once two players sleep in adjacent parallel beds while the sleep
 * story task is unlocked and not yet completed.
 */
public final class SleepCutsceneManager {
    private static final int TRIGGER_DELAY_TICKS = 8;
    private static final int PHOTO_PHASE_START_TICKS = 40;  // generous lower bound for client/server TPS drift
    private static final int POST_PHOTO_HOLD_TICKS = 54;    // flash + reveal + lower camera
    private static final int FADE_IN_TICKS = 16;
    private static final int FADE_OUT_TICKS = 18;

    private static ActiveScene active;
    private static int pendingPairTicks;
    private static UUID pendingA;
    private static UUID pendingB;

    private SleepCutsceneManager() {}

    public static boolean isActive() {
        return active != null;
    }

    public static boolean isActiveIn(ServerWorld world) {
        return active != null && active.world == world;
    }

    public static boolean isParticipant(UUID playerId) {
        return active != null && (active.playerA.equals(playerId) || active.playerB.equals(playerId));
    }

    public static boolean canPhotographerCapture(ServerPlayerEntity player) {
        if (active == null || player == null) return false;
        if (active.phase != Phase.RUNNING || active.photoCaptured) return false;
        return active.photographer.equals(player.getUuid())
                && active.ticks >= PHOTO_PHASE_START_TICKS;
    }

    /** Returns both participants [photographer, partner] if this player is the active photographer. */
    public static List<ServerPlayerEntity> getActiveParticipants(MinecraftServer server, ServerPlayerEntity photographer) {
        if (active == null || !active.photographer.equals(photographer.getUuid())) return List.of();
        List<ServerPlayerEntity> list = new ArrayList<>(2);
        ServerPlayerEntity other = server.getPlayerManager().getPlayer(active.partnerUuid());
        list.add(photographer);
        if (other != null) list.add(other);
        return list;
    }

    public static void onPhotoCaptured(ServerPlayerEntity photographer) {
        ActiveScene scene = active;
        if (scene == null || !scene.photographer.equals(photographer.getUuid()) || scene.photoCaptured) return;
        scene.photoCaptured = true;
        scene.phase = Phase.POST_PHOTO;
        scene.phaseTicks = 0;

        NbtCompound done = new NbtCompound();
        done.putUuid("photographer", scene.photographer);
        sendToScene(scene, "sleep_cutscene_photo_done", done);

        // Shutter sound heard by both players in the room.
        scene.world.playSound(null, scene.bedA, SoundEvents.BLOCK_DISPENSER_LAUNCH,
                SoundCategory.PLAYERS, 0.7f, 1.4f);
    }

    /**Relays the photographer's raised hand angles (sphere azimuth/elevation) so the watching partner sees it move live. */
    public static void handleHandPose(NbtCompound data, ServerPlayerEntity sender) {
        ActiveScene scene = active;
        if (scene == null || sender == null || !scene.photographer.equals(sender.getUuid())) return;
        if (scene.phase != Phase.RUNNING || scene.photoCaptured) return;
        float azim = Math.max(-75.0f, Math.min(75.0f, data.getFloat("azim")));
        float elev = Math.max(15.0f, Math.min(82.0f, data.getFloat("elev")));
        if (!Float.isFinite(azim) || !Float.isFinite(elev)) return;

        ServerPlayerEntity partner = scene.world.getServer().getPlayerManager().getPlayer(scene.partnerUuid());
        if (partner == null) return;
        NbtCompound relay = new NbtCompound();
        relay.putFloat("azim", azim);
        relay.putFloat("elev", elev);
        // Sync camera aim angles so observer sees identical view
        if (data.contains("aimYaw")) {
            relay.putFloat("aimYaw", data.getFloat("aimYaw"));
        }
        if (data.contains("aimPitch")) {
            relay.putFloat("aimPitch", data.getFloat("aimPitch"));
        }
        // Sync zoom level so observer sees same optical zoom
        if (data.contains("zoom")) {
            relay.putDouble("zoom", data.getDouble("zoom"));
        }
        ServerPlayNetworking.send(partner, PolaroidPackets.s2c("sleep_hand_pose", relay));
    }

    public static void reset() {
        active = null;
        pendingPairTicks = 0;
        pendingA = null;
        pendingB = null;
    }

    public static void tick(MinecraftServer server) {
        ActiveScene scene = active;
        if (scene != null) {
            tickActive(server, scene);
            return;
        }
        if (!AlbumServer.isSleepTaskUnlocked() || AlbumServer.isSleepCompleted()) {
            resetPending();
            return;
        }
        if (StoryCampaign.isCameraCutsceneActive() || MeteorCutsceneManager.isBusy()) {
            resetPending();
            return;
        }
        tryFindSleepingPair(server);
    }

    private static void tryFindSleepingPair(MinecraftServer server) {
        List<ServerPlayerEntity> players = server.getPlayerManager().getPlayerList();
        for (int i = 0; i < players.size(); i++) {
            ServerPlayerEntity a = players.get(i);
            if (!a.isSleeping() || a.isSpectator()) continue;
            Optional<BlockPos> optA = a.getSleepingPosition();
            if (optA.isEmpty()) continue;
            BlockPos bedA = optA.get();
            BlockState stateA = a.getServerWorld().getBlockState(bedA);
            if (!(stateA.getBlock() instanceof BedBlock)) continue;
            Direction facingA = stateA.get(BedBlock.FACING);

            for (int j = i + 1; j < players.size(); j++) {
                ServerPlayerEntity b = players.get(j);
                if (b.getServerWorld() != a.getServerWorld() || !b.isSleeping() || b.isSpectator()) continue;
                Optional<BlockPos> optB = b.getSleepingPosition();
                if (optB.isEmpty()) continue;
                BlockPos bedB = optB.get();
                if (!areBedsSideBySide(a.getServerWorld(), bedA, facingA, bedB)) continue;

                boolean samePair = pendingA != null && pendingB != null
                        && ((pendingA.equals(a.getUuid()) && pendingB.equals(b.getUuid()))
                        || (pendingA.equals(b.getUuid()) && pendingB.equals(a.getUuid())));
                if (!samePair) {
                    pendingA = a.getUuid();
                    pendingB = b.getUuid();
                    pendingPairTicks = 1;
                    return;
                }
                pendingPairTicks++;
                if (pendingPairTicks >= TRIGGER_DELAY_TICKS) {
                    resetPending();
                    startScene(a, b, bedA, bedB, facingA);
                }
                return;
            }
        }
        resetPending();
    }

    /** Beds must be directly adjacent side-by-side (parallel heads, perpendicular offset of 1 block). */
    public static boolean areBedsSideBySide(ServerWorld world, BlockPos bedA, Direction facingA, BlockPos bedB) {
        if (bedA.getY() != bedB.getY()) return false;
        int dx = bedB.getX() - bedA.getX();
        int dz = bedB.getZ() - bedA.getZ();
        if (Math.abs(dx) + Math.abs(dz) != 1) return false;
        // Offset must be perpendicular to the bed's head->foot axis.
        if (facingA.getOffsetX() != 0 && dx != 0) return false;
        if (facingA.getOffsetZ() != 0 && dz != 0) return false;
        BlockState stateB = world.getBlockState(bedB);
        if (!(stateB.getBlock() instanceof BedBlock)) return false;
        return stateB.get(BedBlock.FACING) == facingA;
    }

    private static void startScene(ServerPlayerEntity a, ServerPlayerEntity b,
                                   BlockPos bedA, BlockPos bedB, Direction facing) {
        ServerWorld world = a.getServerWorld();
        UUID photographer = world.random.nextBoolean() ? a.getUuid() : b.getUuid();
        ActiveScene scene = new ActiveScene(world, a.getUuid(), b.getUuid(), photographer,
                bedA.toImmutable(), bedB.toImmutable(), facing);
        active = scene;

        NbtCompound data = new NbtCompound();
        data.putUuid("playerA", scene.playerA);
        data.putUuid("playerB", scene.playerB);
        data.putUuid("photographer", scene.photographer);
        data.putInt("ax", bedA.getX());
        data.putInt("ay", bedA.getY());
        data.putInt("az", bedA.getZ());
        data.putInt("bx", bedB.getX());
        data.putInt("by", bedB.getY());
        data.putInt("bz", bedB.getZ());
        data.putString("facing", facing.getName());
        sendToScene(scene, "sleep_cutscene_start", data);

        world.playSound(null, bedA, SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME,
                SoundCategory.PLAYERS, 0.45f, 1.15f);
    }

    private static void tickActive(MinecraftServer server, ActiveScene scene) {
        scene.ticks++;
        ServerPlayerEntity a = server.getPlayerManager().getPlayer(scene.playerA);
        ServerPlayerEntity b = server.getPlayerManager().getPlayer(scene.playerB);
        if (a == null || b == null || a.getServerWorld() != scene.world || b.getServerWorld() != scene.world) {
            abortScene(scene);
            return;
        }
        // If either bed is broken or someone gets out of bed before the fade/wake phase,
        // abort cleanly WITHOUT skipping the night so the scene repeats next time!
        boolean bedsIntact = scene.world.getBlockState(scene.bedA).getBlock() instanceof BedBlock
                && scene.world.getBlockState(scene.bedB).getBlock() instanceof BedBlock;
        if (!bedsIntact || (scene.phase != Phase.FADING_OUT && (!a.isSleeping() || !b.isSleeping()))) {
            abortScene(scene);
            return;
        }
        // Keep nearby mobs (especially creepers) peaceful and oblivious during the photo scene.
        if (scene.ticks % 5 == 0) {
            pacifyNearbyMobs(scene);
        }
        if (scene.phase == Phase.RUNNING) {
            // Unlimited time for the photographer to frame the shot and press LMB.
            return;
        }
        scene.phaseTicks++;
        if (scene.phase == Phase.POST_PHOTO && scene.phaseTicks >= POST_PHOTO_HOLD_TICKS) {
            scene.phase = Phase.FADING_OUT;
            scene.phaseTicks = 0;
            sendFade(scene, "fade_in", FADE_IN_TICKS);
            return;
        }
        if (scene.phase == Phase.FADING_OUT && scene.phaseTicks >= FADE_IN_TICKS + 4) {
            // Skip night and clear weather just like vanilla sleeping.
            skipNightAndWake(scene.world, a, b);
            sendToScene(scene, "sleep_cutscene_end", new NbtCompound());
            sendFade(scene, "fade_out", FADE_OUT_TICKS);
            active = null;
        }
    }

    private static void skipNightAndWake(ServerWorld world, ServerPlayerEntity a, ServerPlayerEntity b) {
        if (world.getGameRules().getBoolean(GameRules.DO_DAYLIGHT_CYCLE)) {
            long nextDay = world.getTimeOfDay() + 24000L;
            world.setTimeOfDay(nextDay - nextDay % 24000L);
        }
        if (world.getGameRules().getBoolean(GameRules.DO_WEATHER_CYCLE) && world.isRaining()) {
            world.resetWeather();
        }
        a.wakeUp(false, true);
        b.wakeUp(false, true);
    }

    private static void abortScene(ActiveScene scene) {
        sendToScene(scene, "sleep_cutscene_end", new NbtCompound());
        active = null;
    }

    /** Clears aggro and defuses nearby creepers so mobs never ruin the outdoor sleep scene. */
    private static void pacifyNearbyMobs(ActiveScene scene) {
        net.minecraft.util.math.Box area = new net.minecraft.util.math.Box(scene.bedA).union(
                new net.minecraft.util.math.Box(scene.bedB)).expand(24.0, 12.0, 24.0);
        List<net.minecraft.entity.mob.MobEntity> mobs = scene.world.getEntitiesByClass(
                net.minecraft.entity.mob.MobEntity.class, area, mob -> mob.isAlive());
        for (net.minecraft.entity.mob.MobEntity mob : mobs) {
            if (mob.getTarget() != null && isParticipant(mob.getTarget().getUuid())) {
                mob.setTarget(null);
            }
            if (mob instanceof net.minecraft.entity.mob.CreeperEntity creeper) {
                creeper.setFuseSpeed(-1);
                if (creeper.getTarget() != null && isParticipant(creeper.getTarget().getUuid())) {
                    creeper.setTarget(null);
                }
            }
        }
    }

    private static void sendFade(ActiveScene scene, String mode, int durationTicks) {
        NbtCompound data = new NbtCompound();
        data.putString("mode", mode);
        data.putInt("duration", durationTicks);
        sendToScene(scene, "cutscene_cinematic", data);
    }

    private static void sendToScene(ActiveScene scene, String action, NbtCompound data) {
        MinecraftServer server = scene.world.getServer();
        PolaroidPackets.S2C packet = PolaroidPackets.s2c(action, data);
        ServerPlayerEntity a = server.getPlayerManager().getPlayer(scene.playerA);
        ServerPlayerEntity b = server.getPlayerManager().getPlayer(scene.playerB);
        if (a != null) ServerPlayNetworking.send(a, packet);
        if (b != null) ServerPlayNetworking.send(b, packet);
    }

    private static void resetPending() {
        pendingPairTicks = 0;
        pendingA = null;
        pendingB = null;
    }

    private enum Phase {
        RUNNING,
        POST_PHOTO,
        FADING_OUT
    }

    private static final class ActiveScene {
        private final ServerWorld world;
        private final UUID playerA;
        private final UUID playerB;
        private final UUID photographer;
        private final BlockPos bedA;
        private final BlockPos bedB;
        private final Direction facing;
        private Phase phase = Phase.RUNNING;
        private int ticks;
        private int phaseTicks;
        private boolean photoCaptured;

        private ActiveScene(ServerWorld world, UUID playerA, UUID playerB, UUID photographer,
                            BlockPos bedA, BlockPos bedB, Direction facing) {
            this.world = world;
            this.playerA = playerA;
            this.playerB = playerB;
            this.photographer = photographer;
            this.bedA = bedA;
            this.bedB = bedB;
            this.facing = facing;
        }

        private UUID partnerUuid() {
            return photographer.equals(playerA) ? playerB : playerA;
        }
    }
}
