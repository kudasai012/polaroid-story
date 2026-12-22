package ru.polaroid.story;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class MeteorCutsceneManager {
    private static final int RADIUS = 50;
    private static final int BLOCKS_PER_TICK = 2500;
    private static final int FADE_TICKS = 20;
    private static final int HOLD_BLACK_TICKS = 10;
    private static final int CUTSCENE_TICKS = 220;
    private static final int SLOT_STRIDE_X = 300;

    private enum Phase { IDLE, COPYING_IN, READY, FADE_OUT_TO_DIM, WAIT_BLACK_TO_DIM, TELEPORT_AND_RUN, RUNNING, FADE_OUT_BACK, WAIT_BLACK_BACK, RETURNING, CLEANING }

    private static Phase phase = Phase.IDLE;
    private static MinecraftServer server;
    private static ServerWorld sourceWorld;
    private static BlockPos sourceCenter;
    private static ServerWorld targetWorld;
    private static int minY;
    private static int maxY;
    private static int copyX;
    private static int copyY;
    private static int copyZ;
    private static int cleanX;
    private static int cleanY;
    private static int cleanZ;
    private static int phaseTicks;
    private static boolean pendingPlay;
    private static final Map<UUID, PlayerSnapshot> snapshots = new HashMap<>();
    private static final List<Participant> participants = new ArrayList<>();

    private record PlayerSnapshot(RegistryKey<World> world, Vec3d pos, float yaw, float pitch, GameMode gameMode) {}
    private record Participant(UUID id, BlockPos targetBase) {
        BlockPos targetCamera() {
            return new BlockPos(targetBase.getX() + RADIUS, sourceCenter.getY(), targetBase.getZ() + RADIUS);
        }
    }

    private MeteorCutsceneManager() {}

    public static boolean isBusy() {
        return phase != Phase.IDLE && phase != Phase.READY;
    }

    public static boolean isPreparing() {
        return phase == Phase.COPYING_IN;
    }

    public static boolean isReady() {
        return phase == Phase.READY;
    }

    public static void onPlayerJoin(ServerPlayerEntity player) {
        if (player == null) return;
        boolean inCutsceneDim = player.getServerWorld().getRegistryKey().equals(ModDimensions.CUTSCENE_WORLD);
        PlayerSnapshot snap = snapshots.get(player.getUuid());
        if (!inCutsceneDim && snap == null) return;

        MinecraftServer srv = player.getServer();
        ServerWorld overworld = srv != null ? srv.getOverworld() : null;
        if (overworld == null) return;

        player.setInvisible(false);
        player.setInvulnerable(false);
        GameMode mode = snap != null ? snap.gameMode() : GameMode.SURVIVAL;
        player.changeGameMode(mode);

        Vec3d targetPos;
        float yaw;
        float pitch;
        ServerWorld targetWorldBack;
        if (snap != null) {
            targetWorldBack = srv.getWorld(snap.world());
            if (targetWorldBack == null) targetWorldBack = overworld;
            targetPos = snap.pos();
            yaw = snap.yaw();
            pitch = snap.pitch();
        } else {
            targetWorldBack = overworld;
            BlockPos spawn = overworld.getSpawnPos();
            targetPos = new Vec3d(spawn.getX() + 0.5, spawn.getY() + 1.0, spawn.getZ() + 0.5);
            yaw = player.getYaw();
            pitch = player.getPitch();
        }

        player.fallDistance = 0.0f;
        player.setVelocity(Vec3d.ZERO);
        if (player.getServerWorld() != targetWorldBack) {
            player.teleport(targetWorldBack, targetPos.x, targetPos.y, targetPos.z, yaw, pitch);
        } else {
            player.networkHandler.requestTeleport(targetPos.x, targetPos.y, targetPos.z, yaw, pitch);
        }

        NbtCompound clear = new NbtCompound();
        clear.putString("mode", "clear");
        ServerPlayNetworking.send(player, ru.polaroid.story.network.PolaroidPackets.s2c("cutscene_cinematic", clear));
        NbtCompound fadeOut = new NbtCompound();
        fadeOut.putString("mode", "fade_out");
        fadeOut.putInt("duration", 10);
        ServerPlayNetworking.send(player, ru.polaroid.story.network.PolaroidPackets.s2c("cutscene_cinematic", fadeOut));

        snapshots.remove(player.getUuid());
        participants.removeIf(p -> p.id().equals(player.getUuid()));
        PolaroidStoryMod.LOGGER.warn("Player {} was recovered from cutscene dimension/state.", player.getGameProfile().getName());
    }

    public static void tick(MinecraftServer srv) {
        if (phase == Phase.IDLE) return;
        if (server == null || server != srv) {
            reset();
            return;
        }
        syncTimeAndWeather();
        switch (phase) {
            case COPYING_IN -> tickCopyIn();
            case READY -> tickReady();
            case FADE_OUT_TO_DIM -> tickFadeOutToDim();
            case WAIT_BLACK_TO_DIM -> tickWaitBlackToDim();
            case TELEPORT_AND_RUN -> tickTeleportAndRun();
            case RUNNING -> tickRunning();
            case FADE_OUT_BACK -> tickFadeOutBack();
            case WAIT_BLACK_BACK -> tickWaitBlackBack();
            case RETURNING -> tickReturning();
            case CLEANING -> tickCleaning();
            default -> { }
        }
    }

    private static void syncTimeAndWeather() {
        if (sourceWorld == null || targetWorld == null) return;
        targetWorld.setTimeOfDay(sourceWorld.getTimeOfDay());
        int clear = sourceWorld.isRaining() ? 0 : 6000;
        int rain = sourceWorld.isRaining() ? 6000 : 0;
        targetWorld.setWeather(clear, rain, sourceWorld.isRaining(), sourceWorld.isThundering());
    }

    public static boolean prepare(ServerWorld srcWorld, BlockPos craterCenter) {
        if (phase != Phase.IDLE) return false;
        MinecraftServer srv = srcWorld.getServer();
        ServerWorld tgtWorld = ModDimensions.cutsceneWorld(srv);
        if (tgtWorld == null) {
            PolaroidStoryMod.LOGGER.warn("Cutscene dimension {} is missing; falling back.", ModDimensions.CUTSCENE_WORLD.getValue());
            return false;
        }

        server = srv;
        sourceWorld = srcWorld;
        sourceCenter = craterCenter.toImmutable();
        targetWorld = tgtWorld;
        minY = Math.max(srcWorld.getBottomY() + 1, craterCenter.getY() - 35);
        maxY = Math.min(srcWorld.getTopY() - 2, craterCenter.getY() + 45);
        copyX = -RADIUS;
        copyY = minY;
        copyZ = -RADIUS;
        cleanX = -RADIUS;
        cleanY = minY;
        cleanZ = -RADIUS;
        phaseTicks = 0;
        pendingPlay = false;
        snapshots.clear();
        participants.clear();

        List<ServerPlayerEntity> picked = new ArrayList<>();
        for (ServerPlayerEntity player : srv.getPlayerManager().getPlayerList()) {
            if (player.getServerWorld() == sourceWorld) picked.add(player);
        }
        if (picked.isEmpty()) {
            for (ServerPlayerEntity player : srv.getPlayerManager().getPlayerList()) picked.add(player);
        }

        int slotBaseZ = 1000 + (int) ((srcWorld.getTime() / 20L) % 8L) * 400;
        for (int i = 0; i < picked.size(); i++) {
            ServerPlayerEntity player = picked.get(i);
            snapshots.put(player.getUuid(), new PlayerSnapshot(player.getServerWorld().getRegistryKey(),
                    player.getPos(), player.getYaw(), player.getPitch(), player.interactionManager.getGameMode()));
            BlockPos base = new BlockPos(1000 + i * SLOT_STRIDE_X, 100, slotBaseZ);
            participants.add(new Participant(player.getUuid(), base));
        }

        phase = Phase.COPYING_IN;
        PolaroidStoryMod.LOGGER.info("Meteor cutscene: preparing crater area around {} into {} for {} player(s), y=[{}..{}]",
                sourceCenter, ModDimensions.CUTSCENE_WORLD.getValue(), participants.size(), minY, maxY);
        return true;
    }

    public static boolean requestPlay(ServerWorld srcWorld, BlockPos craterCenter) {
        if (phase == Phase.IDLE) {
            if (!prepare(srcWorld, craterCenter)) return false;
        }
        if (phase == Phase.COPYING_IN || phase == Phase.READY) {
            pendingPlay = true;
            return true;
        }
        return phase != Phase.CLEANING;
    }

    private static void tickCopyIn() {
        if (sourceWorld == null || targetWorld == null) { reset(); return; }
        int budget = BLOCKS_PER_TICK;
        while (budget-- > 0) {
            if (copyX > RADIUS) {
                phase = Phase.READY;
                phaseTicks = 0;
                PolaroidStoryMod.LOGGER.info("Meteor cutscene: copy complete, ready for click.");
                return;
            }

            int sx = sourceCenter.getX() + copyX;
            int sy = copyY;
            int sz = sourceCenter.getZ() + copyZ;
            BlockPos srcPos = new BlockPos(sx, sy, sz);
            BlockState state = sourceWorld.getBlockState(srcPos);
            if (!state.isAir()) {
                BlockEntity be = state.hasBlockEntity() ? sourceWorld.getBlockEntity(srcPos) : null;
                NbtCompound beNbt = null;
                if (be != null) {
                    beNbt = be.createNbtWithId(sourceWorld.getRegistryManager());
                }
                for (Participant p : participants) {
                    BlockPos dstPos = targetPos(p, copyX, copyY, copyZ);
                    targetWorld.setBlockState(dstPos, state, Block.NOTIFY_LISTENERS, 0);
                    if (beNbt != null) {
                        NbtCompound nbt = beNbt.copy();
                        nbt.putInt("x", dstPos.getX());
                        nbt.putInt("y", dstPos.getY());
                        nbt.putInt("z", dstPos.getZ());
                        BlockEntity tgtBe = targetWorld.getBlockEntity(dstPos);
                        if (tgtBe != null) {
                            tgtBe.read(nbt, targetWorld.getRegistryManager());
                            tgtBe.markDirty();
                        }
                    }
                }
            }

            copyZ++;
            if (copyZ > RADIUS) {
                copyZ = -RADIUS;
                copyY++;
                if (copyY > maxY) {
                    copyY = minY;
                    copyX++;
                }
            }
        }
    }

    private static BlockPos targetPos(Participant p, int dx, int y, int dz) {
        return new BlockPos(p.targetBase().getX() + (dx + RADIUS), y, p.targetBase().getZ() + (dz + RADIUS));
    }

    private static void tickFadeOutToDim() {
        phaseTicks++;
        if (phaseTicks >= FADE_TICKS) {
            phase = Phase.WAIT_BLACK_TO_DIM;
            phaseTicks = 0;
        }
    }

    private static void tickReady() {
        if (!pendingPlay) return;
        pendingPlay = false;
        phase = Phase.FADE_OUT_TO_DIM;
        phaseTicks = 0;
        sendFade("fade_in", FADE_TICKS);
    }

    private static void tickWaitBlackToDim() {
        phaseTicks++;
        if (phaseTicks >= HOLD_BLACK_TICKS) {
            phase = Phase.TELEPORT_AND_RUN;
            phaseTicks = 0;
        }
    }

    private static void tickTeleportAndRun() {
        for (int i = 0; i < participants.size(); i++) {
            Participant p = participants.get(i);
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(p.id());
            if (player == null) continue;

            player.setInvisible(false);
            player.setInvulnerable(true);
            player.changeGameMode(GameMode.ADVENTURE);

            BlockPos targetCamera = p.targetCamera();
            Vec3d spot = targetCutsceneSpot(targetWorld, targetCamera, 0, 1);
            float yaw = (float) Math.toDegrees(Math.atan2(-(targetCamera.getX() + 0.5 - spot.x),
                    (targetCamera.getZ() + 0.5 - spot.z)));
            if (player.getServerWorld() != targetWorld) {
                player.teleport(targetWorld, spot.x, spot.y, spot.z, yaw, 10.0f);
            } else {
                player.networkHandler.requestTeleport(spot.x, spot.y, spot.z, yaw, 10.0f);
            }
            player.setVelocity(Vec3d.ZERO);

            NbtCompound data = new NbtCompound();
            data.putInt("x", targetCamera.getX());
            data.putInt("y", targetCamera.getY());
            data.putInt("z", targetCamera.getZ());
            data.putInt("duration", CUTSCENE_TICKS);
            ServerPlayNetworking.send(player, ru.polaroid.story.network.PolaroidPackets.s2c("story_camera_cutscene", data));
        }

        sendFade("fade_out", FADE_TICKS);
        phase = Phase.RUNNING;
        phaseTicks = 0;
    }

    private static Vec3d targetCutsceneSpot(ServerWorld world, BlockPos cameraPos, int index, int total) {
        double baseAngle = Math.PI / 2.0;
        double angle = baseAngle + (index - (total - 1) / 2.0) * 0.35;
        double radius = 4.8 + (index % 2) * 0.4;
        for (int attempt = 0; attempt < 8; attempt++) {
            double r = radius + attempt * 0.4;
            int x = net.minecraft.util.math.MathHelper.floor(cameraPos.getX() + 0.5 + Math.cos(angle) * r);
            int z = net.minecraft.util.math.MathHelper.floor(cameraPos.getZ() + 0.5 + Math.sin(angle) * r);
            int y = world.getTopY(net.minecraft.world.Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos floor = new BlockPos(x, y - 1, z);
            BlockState state = world.getBlockState(floor);
            if (!state.isAir() && state.getFluidState().isEmpty()) {
                return new Vec3d(x + 0.5, y, z + 0.5);
            }
        }
        return new Vec3d(cameraPos.getX() + 0.5, cameraPos.getY() + 1.0, cameraPos.getZ() + 4.5);
    }

    private static void tickRunning() {
        phaseTicks++;
        if (phaseTicks == 110) {
            for (Participant p : participants) {
                BlockPos cam = p.targetCamera();
                if (targetWorld != null && targetWorld.getBlockState(cam).isOf(ModBlocks.STORY_CAMERA)) {
                    targetWorld.setBlockState(cam, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
        }
        if (phaseTicks >= CUTSCENE_TICKS) {
            phase = Phase.FADE_OUT_BACK;
            phaseTicks = 0;
            sendFade("fade_in", FADE_TICKS);
        }
    }

    private static void tickFadeOutBack() {
        phaseTicks++;
        if (phaseTicks >= FADE_TICKS) {
            phase = Phase.WAIT_BLACK_BACK;
            phaseTicks = 0;
        }
    }

    private static void tickWaitBlackBack() {
        phaseTicks++;
        if (phaseTicks >= HOLD_BLACK_TICKS) {
            phase = Phase.RETURNING;
            phaseTicks = 0;
        }
    }

    private static void tickReturning() {
        for (Participant p : participants) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(p.id());
            PlayerSnapshot snap = snapshots.get(p.id());
            if (player == null || snap == null) continue;
            ServerWorld backWorld = server.getWorld(snap.world());
            if (backWorld == null) backWorld = sourceWorld;
            player.setInvisible(false);
            player.setInvulnerable(false);
            player.changeGameMode(snap.gameMode());
            player.fallDistance = 0.0f;
            player.setVelocity(Vec3d.ZERO);
            if (player.getServerWorld() != backWorld) {
                player.teleport(backWorld, snap.pos().x, snap.pos().y, snap.pos().z, snap.yaw(), snap.pitch());
            } else {
                player.networkHandler.requestTeleport(snap.pos().x, snap.pos().y, snap.pos().z, snap.yaw(), snap.pitch());
            }
        }
        sendFade("fade_out", FADE_TICKS);
        StoryCampaign.grantAfterMeteorCutscene();
        phase = Phase.CLEANING;
        phaseTicks = 0;
    }

    private static void tickCleaning() {
        if (targetWorld == null) { reset(); return; }
        int budget = BLOCKS_PER_TICK;
        while (budget-- > 0) {
            if (cleanX > RADIUS) {
                PolaroidStoryMod.LOGGER.info("Meteor cutscene: cleanup complete.");
                reset();
                return;
            }

            for (Participant p : participants) {
                BlockPos dstPos = targetPos(p, cleanX, cleanY, cleanZ);
                if (!targetWorld.getBlockState(dstPos).isAir()) {
                    targetWorld.setBlockState(dstPos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS, 0);
                    targetWorld.removeBlockEntity(dstPos);
                }
            }

            cleanZ++;
            if (cleanZ > RADIUS) {
                cleanZ = -RADIUS;
                cleanY++;
                if (cleanY > maxY) {
                    cleanY = minY;
                    cleanX++;
                }
            }
        }
    }

    private static void sendFade(String mode, int durationTicks) {
        NbtCompound data = new NbtCompound();
        data.putString("mode", mode);
        data.putInt("duration", durationTicks);
        sendToParticipants("cutscene_cinematic", data);
    }

    private static void sendToParticipants(String action, NbtCompound data) {
        if (server == null) return;
        var packet = ru.polaroid.story.network.PolaroidPackets.s2c(action, data);
        for (Participant p : participants) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(p.id());
            if (player != null) {
                ServerPlayNetworking.send(player, packet);
            }
        }
    }

    private static void reset() {
        phase = Phase.IDLE;
        server = null;
        sourceWorld = null;
        sourceCenter = null;
        targetWorld = null;
        pendingPlay = false;
        participants.clear();
        snapshots.clear();
    }
}
