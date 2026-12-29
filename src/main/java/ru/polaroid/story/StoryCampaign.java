package ru.polaroid.story;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.enums.BlockHalf;
import net.minecraft.util.math.Direction;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.server.world.ChunkTicketType;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One-time story intro: countdown, falling camera artifact, and shared unlock. */
public final class StoryCampaign {
    private static final String ARTIFACT_NAME = "Камера начала истории";
    private static final int COUNTDOWN_TICKS = 60;
    /** ~25 seconds of descent; visible, but not painfully long. */
    private static final int FLIGHT_DURATION_TICKS = 500; // 25 seconds
    /** Radius of the hole the meteor burns through mountains and tall trees. */
    private static final double FLIGHT_TUNNEL_RADIUS = 1.65;
    private static final ChunkTicketType<ChunkPos> METEOR_TICKET = ChunkTicketType.create(
            "polaroid_story_meteor", Comparator.comparingLong(ChunkPos::toLong));
    // Sky mushroom cloud: stays full while far away, thins only when the player
    // approaches the crater; the cap is kept below the vanilla cloud layer.
    private static final double SKY_DUST_NEAR = 45.0;
    private static final double SKY_DUST_FAR = 420.0;
    private static final double SKY_DUST_MAX_DISTANCE = 768.0;
    // Faint green aura around the landed camera object.
    private static final DustParticleEffect AURA_DUST_GREEN =
            new DustParticleEffect(new Vector3f(0.12f, 0.95f, 0.28f), 1.45f);
    private static final DustParticleEffect AURA_DUST_LIME =
            new DustParticleEffect(new Vector3f(0.55f, 1.0f, 0.42f), 1.0f);
    private static StoryCampaign active;

    private final MinecraftServer server;
    private final Path stateFile;
    private boolean cameraGranted;
    private boolean storyStarted;
    private boolean startedThisRun;
    private int countdownTicks;
    private ItemEntity fallingCamera;
    private Vec3d flightStart;
    private Vec3d flightTarget;
    private int flightTicks;
    private double fallingVelocityX;
    private double fallingVelocityY;
    private double fallingVelocityZ;
    private ChunkPos meteorTicketPos;
    private ServerWorld meteorTicketWorld;
    private BlockPos plannedLanding;
    private boolean plannedWaterLanding;
    private ServerPlayerEntity initiator;
    private boolean impactPlayed;
    private int storyTicks;
    private BlockPos storyCameraPos;
    private ServerWorld storyCameraWorld;
    private final Set<UUID> arrivedPlayers = new HashSet<>();
    // Shared cutscene: started once when any player approaches the landed camera.
    private boolean cameraCutsceneActive;
    private int cameraCutsceneTicks;
    private ServerWorld cameraCutsceneWorld;
    private BlockPos cameraCutscenePos;
    private boolean cameraCutsceneCameraRemoved;
    private boolean cameraCutsceneTeleported;
    private int storyItemDropLockTicks;

    private StoryCampaign(MinecraftServer server) {
        this.server = server;
        this.stateFile = server.getSavePath(WorldSavePath.ROOT)
                .resolve("polaroid_story").resolve("story-state.json");
        load();
    }

    public static void registerEvents() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> active = new StoryCampaign(server));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (active != null && active.server == server) {
                // Chunk tickets are runtime-only. Always release them before the
                // campaign instance goes away, including shutdown during flight.
                active.releaseMeteorTicket();
                active = null;
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            MeteorCutsceneManager.tick(server);
            if (active != null && active.server == server) active.tick();
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            MeteorCutsceneManager.onPlayerJoin(handler.player);
            if (active == null || active.server != server) return;
            ServerPlayerEntity player = handler.player;
            if (active.cameraGranted) active.grantTo(player);
            else active.removeStarterItems(player);
        });
        AttackBlockCallback.EVENT.register((player, world, hand, pos, direction) -> {
            if (world.isClient) return ActionResult.PASS;
            if (player instanceof ServerPlayerEntity serverPlayer
                    && world.getBlockState(pos).isOf(ModBlocks.STORY_CAMERA)) {
                beginStoryCameraCutscene(serverPlayer, pos);
                return ActionResult.SUCCESS;
            }
            return ActionResult.PASS;
        });
        // The airborne prop is only a visual cutscene entity. Interaction is handled
        // by the stationary StoryCameraBlock placed when it lands.
    }

    public static int start(ServerPlayerEntity initiator) {
        StoryCampaign campaign = active;
        if (campaign == null || campaign.cameraGranted || campaign.storyStarted || campaign.startedThisRun) return 0;
        campaign.storyStarted = true;
        campaign.storyItemDropLockTicks = 0;
        campaign.save();
        campaign.startedThisRun = true;
        campaign.initiator = initiator;
        campaign.countdownTicks = COUNTDOWN_TICKS;
        for (ServerPlayerEntity player : campaign.server.getPlayerManager().getPlayerList()) {
            campaign.removeStarterItems(player);
            if (player.getServerWorld() == initiator.getServerWorld()) {
                player.sendMessage(Text.literal("3…").formatted(Formatting.GOLD), true);
            }
        }
        return 1;
    }

    private void tick() {
        storyTicks++;
        if (storyItemDropLockTicks > 0) storyItemDropLockTicks--;
        if (storyTicks % 20 == 0) {
            syncPocketBackpacks();
        }
        if (countdownTicks > 0) {
            countdownTicks--;
            if (countdownTicks == 40) broadcastCountdown("2…");
            if (countdownTicks == 20) broadcastCountdown("1…");
            if (countdownTicks == 0) spawnFallingCamera();
        }
        if (cameraCutsceneActive) {
            cameraCutsceneTicks++;
            // Stage 1: fade to black, then teleport everyone to the crater while
            // the screen is dark and fade back in. This makes the transition smooth
            // for every player instead of an abrupt position jump.
            if (!cameraCutsceneTeleported && cameraCutsceneTicks >= 10) {
                cameraCutsceneTeleported = true;
                teleportCutscenePlayers();
            }
            // Pickup moment: remove the physical camera block, keep cutscene running.
            if (cameraCutsceneTeleported && !cameraCutsceneCameraRemoved && cameraCutsceneTicks >= 110) {
                cameraCutsceneCameraRemoved = true;
                if (cameraCutsceneWorld != null && cameraCutscenePos != null
                        && cameraCutsceneWorld.getBlockState(cameraCutscenePos).isOf(ModBlocks.STORY_CAMERA)) {
                    cameraCutsceneWorld.setBlockState(cameraCutscenePos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    cameraCutsceneWorld.playSound(null, cameraCutscenePos, SoundEvents.ENTITY_ITEM_PICKUP,
                            SoundCategory.PLAYERS, 0.9f, 1.1f);
                }
            }
            if (cameraCutsceneTicks == 212) {
                // Fade to black right before control returns to the player.
                sendCinematicFade("fade_in", 12);
            }
            if (cameraCutsceneTicks >= 230) { // fade + ~11s: walk + kneel + pickup + stand + turn
                finishCameraCutscene();
            }
        }
        if (fallingCamera != null && !fallingCamera.isRemoved()
                && fallingCamera.getWorld() instanceof ServerWorld serverWorld
                && flightTicks < FLIGHT_DURATION_TICKS) {
            int remainingTicks = FLIGHT_DURATION_TICKS - flightTicks;
            sendFlightCountdown(serverWorld, remainingTicks);
            // Move a temporary server ticket along the meteor's path so its chunk
            // stays ticking even when no player is nearby. Radius 31 keeps the
            // central chunk active; the ticket is released as the meteor advances.
            flightTicks++;
            double progress = Math.min(1.0, flightTicks / (double) FLIGHT_DURATION_TICKS);
            Vec3d from = fallingCamera.getPos();
            Vec3d to = flightStart != null && flightTarget != null
                    ? new Vec3d(
                    MathHelper.lerp(progress, flightStart.x, flightTarget.x),
                    MathHelper.lerp(progress, flightStart.y, flightTarget.y),
                    MathHelper.lerp(progress, flightStart.z, flightTarget.z))
                    : from.add(fallingVelocityX, fallingVelocityY, fallingVelocityZ);
            updateMeteorTicket(serverWorld, BlockPos.ofFloored(to.x, to.y, to.z));
            // Drive the artifact along an exact scripted diagonal line toward the
            // planned landing. Positioning directly (instead of re-applying item
            // velocity, which vanilla drag/gravity would shorten by ~2%) keeps
            // the final point precisely inside the 500-800 block circle and on
            // the planned landing column.
            fallingCamera.setPosition(to.x, to.y, to.z);
            fallingCamera.setVelocity(Vec3d.ZERO);
            fallingCamera.setFireTicks(0);
            // A mountain ridge, tall tree or building on the way never stops the
            // meteor: it punches a through-tunnel and keeps falling. Impact always
            // happens at the planned landing on the fixed 25s timeline, so every
            // countdown message in chat matches the real collision time.
            carveFlightTunnel(serverWorld, from, to);
            emitFlightTrail(serverWorld, fallingCamera.getPos());
            emitMeteorSkyBeacon(serverWorld, fallingCamera.getPos());
        }
        boolean reachesWaterSurface = fallingCamera != null && !fallingCamera.isRemoved()
                && plannedWaterLanding && plannedLanding != null
                && fallingCamera.getY() <= plannedLanding.getY() + 1.5
                && Math.pow(fallingCamera.getX() - plannedLanding.getX() - 0.5, 2)
                + Math.pow(fallingCamera.getZ() - plannedLanding.getZ() - 0.5, 2) < 9.0;
        boolean waterImpact = fallingCamera != null && !fallingCamera.isRemoved()
                && (fallingCamera.isTouchingWater() || reachesWaterSurface);
        // Impact is purely timeline-driven: it always fires when the scripted
        // descent reaches the planned landing, never earlier on an obstacle.
        boolean reachesPlannedLanding = fallingCamera != null && !fallingCamera.isRemoved()
                && flightTicks >= FLIGHT_DURATION_TICKS;
        if (fallingCamera != null && !fallingCamera.isRemoved()
                && (reachesPlannedLanding || waterImpact) && !impactPlayed) {
            impactPlayed = true;
            World world = fallingCamera.getWorld();
            if (world instanceof ServerWorld sw) {
                sendScreenShake(sw, 2.5f, 45);
            }
            BlockPos landingCenter = waterImpact && plannedLanding != null
                    ? plannedLanding
                    : fallingCamera.getBlockPos();
            Vec3d impactPos = waterImpact && plannedLanding != null
                    ? new Vec3d(plannedLanding.getX() + 0.5, plannedLanding.getY() + 1.1,
                    plannedLanding.getZ() + 0.5)
                    : fallingCamera.getPos();
            if (world instanceof ServerWorld serverWorld) {
                BlockPos cameraBlockPos = waterImpact
                        ? createWaterImpactSurface(serverWorld, landingCenter)
                        : createImpactCrater(serverWorld, landingCenter, false);
                serverWorld.setBlockState(cameraBlockPos, ModBlocks.STORY_CAMERA.getDefaultState(), Block.NOTIFY_ALL);
                storyCameraPos = cameraBlockPos.toImmutable();
                storyCameraWorld = serverWorld;
                save();
                fallingCamera.discard();
            }
            releaseMeteorTicket();
            BlockPos soundPos = BlockPos.ofFloored(impactPos);
            if (waterImpact) {
                world.playSound(null, soundPos, SoundEvents.ENTITY_PLAYER_SPLASH_HIGH_SPEED,
                        SoundCategory.BLOCKS, 1.0f, 0.8f);
            }
            world.playSound(null, soundPos, SoundEvents.BLOCK_ANVIL_LAND,
                    SoundCategory.BLOCKS, 0.75f, 1.35f);
            if (world instanceof ServerWorld serverWorld) {
                emitImpactBurst(serverWorld, impactPos, waterImpact);
            }
            arrivedPlayers.clear();
        }
        tickStoryCameraAura();
    }

    /**
     * Punches a narrow tunnel through whatever lies on the current flight
     * segment (mountains, tall trees, buildings), so the meteor visibly burns
     * through instead of stopping or clipping invisibly into a hillside. The
     * crater footprint around the planned landing is left untouched: the actual
     * impact carves that area.
     */
    private void carveFlightTunnel(ServerWorld world, Vec3d from, Vec3d to) {
        if (plannedLanding == null) return;
        double landingX = plannedLanding.getX() + 0.5;
        double landingZ = plannedLanding.getZ() + 0.5;
        double skipRadius = CraterGeometry.RIM_RADIUS + 1.0;
        double segLen = from.distanceTo(to);
        int steps = Math.max(1, (int) Math.ceil(segLen / 0.45));
        int r = (int) Math.ceil(FLIGHT_TUNNEL_RADIUS);
        double r2 = FLIGHT_TUNNEL_RADIUS * FLIGHT_TUNNEL_RADIUS;
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int s = 0; s <= steps; s++) {
            double k = s / (double) steps;
            double cx = MathHelper.lerp(k, from.x, to.x);
            double cy = MathHelper.lerp(k, from.y, to.y);
            double cz = MathHelper.lerp(k, from.z, to.z);
            if (Math.hypot(cx - landingX, cz - landingZ) < skipRadius) continue;
            int bx = MathHelper.floor(cx);
            int by = MathHelper.floor(cy);
            int bz = MathHelper.floor(cz);
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dy * dy + dz * dz > r2) continue;
                        pos.set(bx + dx, by + dy, bz + dz);
                        if (!world.isInBuildLimit(pos)) continue;
                        BlockState state = world.getBlockState(pos);
                        if (state.isAir() || state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)
                                || state.hasBlockEntity()) continue;
                        world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }
    }

    private void sendFlightCountdown(ServerWorld world, int remainingTicks) {
        if (flightTicks == 1) {
            sendScreenShake(world, 1.2f, 30);
            // Derive the announced seconds from the same tick counter that drives
            // the scripted descent, so the chat timer always matches real impact.
            int seconds = Math.max(1, (int) Math.ceil(remainingTicks / 20.0));
            broadcastObfuscated("В небе засечён неопознанный объект. Он приземлится примерно через " + seconds + "...");
        }
        if (remainingTicks == 20 * 20) broadcastObfuscated("20...");
        if (remainingTicks == 15 * 20) broadcastObfuscated("15...");
        if (remainingTicks == 10 * 20) broadcastObfuscated("10...");
        if (remainingTicks == 5 * 20) broadcastObfuscated("5...");
        if (remainingTicks == 3 * 20) broadcastObfuscated("3...");
        if (remainingTicks == 2 * 20) broadcastObfuscated("2...");
        if (remainingTicks == 1 * 20) broadcastObfuscated("1...");

        // Show compass only after landing (storyCameraPos set). During flight keep sky mystery.
    }

    private void broadcastObfuscated(String plain) {
        Text msg = Text.empty()
                .append(Text.literal("??? ").formatted(Formatting.DARK_PURPLE, Formatting.OBFUSCATED))
                .append(Text.literal(plain).formatted(Formatting.LIGHT_PURPLE))
                .append(Text.literal(" ???").formatted(Formatting.DARK_PURPLE, Formatting.OBFUSCATED));
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(msg, false);
        }
    }

    private void sendScreenShake(ServerWorld world, float intensity, int durationTicks) {
        NbtCompound data = new NbtCompound();
        data.putFloat("intensity", intensity);
        data.putInt("duration", durationTicks);
        ru.polaroid.story.network.PolaroidPackets.S2C packet =
                ru.polaroid.story.network.PolaroidPackets.s2c("screen_shake", data);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (player.getServerWorld() == world) {
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
            }
        }
    }

    /**
     * Long smoke trail behind the falling meteor. Kept reasonably cheap but
     * stretched far back along the flight path so the trail is clearly visible.
     */
    private void emitFlightTrail(ServerWorld world, Vec3d trail) {
        if (storyTicks % 2 != 0) return;
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != world) continue;
            world.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                    trail.x, trail.y - 0.1, trail.z, 8, 0.9, 0.7, 0.9, 0.01);
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                    trail.x, trail.y + 0.1, trail.z, 6, 0.8, 0.7, 0.8, 0.008);
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                    trail.x, trail.y + 0.2, trail.z, 2, 0.6, 0.6, 0.6, 0.004);

            // Long trail behind the meteor: sample points backwards along its velocity.
            for (int i = 1; i <= 28; i++) {
                double t = i * 2.2; // ticks behind
                double px = trail.x - fallingVelocityX * t * 4.0;
                double py = trail.y - fallingVelocityY * t * 4.0;
                double pz = trail.z - fallingVelocityZ * t * 4.0;
                double spread = 0.45 + i * 0.05;
                world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                        px, py, pz, 1, spread, 0.25, spread, 0.002);
                if (i % 2 == 0) {
                    world.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                            px, py, pz, 1, spread * 0.7, 0.2, spread * 0.7, 0.002);
                }
            }
        }
    }

    /**
     * Constant sky beacon above the meteor while it flies. Visible from far away,
     * and it thins out / drops as the player gets close (same idea as sky dust)
     * so it guides approach without lingering as a noisy close-range cloud.
     */
    private void emitMeteorSkyBeacon(ServerWorld world, Vec3d meteorPos) {
        if (storyTicks % 5 != 0) return;
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != world) continue;
            double distance = Math.sqrt(viewer.squaredDistanceTo(meteorPos.x, viewer.getY(), meteorPos.z));
            if (distance > SKY_DUST_MAX_DISTANCE) continue;
            double far = clamp((distance - SKY_DUST_NEAR) / (SKY_DUST_FAR - SKY_DUST_NEAR), 0.0, 1.0);
            double density = smoothstep(Math.max(0.15, far));
            double topY = Math.min(world.getTopY() - 6, meteorPos.y + 40.0 + 120.0 * far);
            double spread = 2.5 + 14.0 * far;
            int count = Math.max(2, (int) Math.round(3.0 + 10.0 * density));
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                    meteorPos.x, topY, meteorPos.z, count, spread, 2.5 + 6.0 * far, spread, 0.002);
            world.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                    meteorPos.x, topY - 6.0 * far, meteorPos.z, Math.max(1, count / 2),
                    spread * 0.8, 1.4, spread * 0.8, 0.001);
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                    meteorPos.x, topY - 12.0 * far, meteorPos.z, Math.max(1, count / 2),
                    spread * 0.7, 2.0, spread * 0.7, 0.001);
            // A tall column so it's visible as a "sky trail".
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                    meteorPos.x, topY + 18.0 * far, meteorPos.z, Math.max(1, count / 2),
                    spread * 0.5, 8.0 + 10.0 * far, spread * 0.5, 0.001);
        }
    }

    private void emitImpactBurst(ServerWorld world, Vec3d impact, boolean waterImpact) {
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != world) continue;
            if (waterImpact) {
                // Splash, steam and boiling water around the hot raft at the surface.
                world.spawnParticles(viewer, ParticleTypes.SPLASH, true,
                        impact.x, impact.y, impact.z, 70, 2.4, 0.5, 2.4, 0.35);
                world.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                        impact.x, impact.y + 0.2, impact.z, 46, 2.8, 0.6, 2.8, 0.08);
                world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                        impact.x, impact.y + 0.3, impact.z, 34, 2.2, 0.9, 2.2, 0.02);
                world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                        impact.x, impact.y - 0.1, impact.z, 26, 4.8, 0.15, 4.8, 0.01);
            } else {
                world.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                        impact.x, impact.y + 0.2, impact.z, 70, 4.2, 0.7, 4.2, 0.12);
                world.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                        impact.x, impact.y + 0.6, impact.z, 56, 3.6, 0.9, 3.6, 0.06);
                world.spawnParticles(viewer, ParticleTypes.CRIT, true,
                        impact.x, impact.y + 0.4, impact.z, 30, 1.8, 0.8, 1.8, 0.08);
                world.spawnParticles(viewer, ParticleTypes.EXPLOSION, true,
                        impact.x, impact.y + 0.5, impact.z, 3, 1.6, 0.5, 1.6, 0.0);
            }
        }
    }

    private void tickStoryCameraAura() {
        if (storyCameraPos == null || storyCameraWorld == null) return;
        if (storyTicks % 10 == 0) {
            boolean someoneClose = false;
            for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
                if (viewer.getServerWorld() != storyCameraWorld) continue;
                double meters = Math.sqrt(viewer.squaredDistanceTo(storyCameraPos.getX() + 0.5,
                        storyCameraPos.getY() + 0.5, storyCameraPos.getZ() + 0.5));
                if (meters <= 16.0) {
                    if (arrivedPlayers.add(viewer.getUuid())) {
                        viewer.sendMessage(Text.literal("Вы прибыли к неопознанному объекту.")
                                .formatted(Formatting.GREEN), true);
                        // Arrival cue is intentionally distinct from the XP-orb pickup cue.
                        viewer.playSoundToPlayer(SoundEvents.BLOCK_BELL_USE,
                                SoundCategory.PLAYERS, 2.0f, 1.0f);
                    }
                    if (meters <= 7.0) someoneClose = true;
                } else if (!arrivedPlayers.contains(viewer.getUuid())) {
                    String arrow = directionArrow(viewer, storyCameraPos.getX() + 0.5, storyCameraPos.getZ() + 0.5);
                    viewer.sendMessage(Text.literal(arrow + " " + Math.round(meters) + " м")
                            .formatted(Formatting.YELLOW), true);
                }
            }
            // Start the shared cutscene once a player is close enough to the camera.
            if (someoneClose && !cameraCutsceneActive && !cameraGranted && !MeteorCutsceneManager.isBusy()) {
                startCameraCutsceneOrManager(storyCameraWorld, storyCameraPos);
            }
        }
        // The dusty sky cloud is viewer-relative and does not require the crater
        // chunk to be loaded on the server.
        if (storyTicks % 5 == 0) {
            for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
                if (viewer.getServerWorld() == storyCameraWorld) emitSkyDust(viewer);
            }
        }
        if (!storyCameraWorld.isChunkLoaded(storyCameraPos)) return;
        if (!storyCameraWorld.getBlockState(storyCameraPos).isOf(ModBlocks.STORY_CAMERA)) {
            storyCameraPos = null;
            storyCameraWorld = null;
            save();
            return;
        }
        emitAura();
    }

    /**
     * Mushroom-cloud explosion hanging above the crater. It is big and dense while
     * the viewer is far away, then thins out and disappears only as they get
     * closer. The whole cloud stays below the vanilla cloud layer (y=192) so
     * clouds never hide it.
     */
    private void emitSkyDust(ServerPlayerEntity viewer) {
        double cx = storyCameraPos.getX() + 0.5;
        double cy = storyCameraPos.getY() + 0.5;
        double cz = storyCameraPos.getZ() + 0.5;
        double distance = Math.sqrt(viewer.squaredDistanceTo(cx, viewer.getY(), cz));
        if (distance > SKY_DUST_MAX_DISTANCE) return;
        double far = clamp((distance - SKY_DUST_NEAR) / (SKY_DUST_FAR - SKY_DUST_NEAR), 0.0, 1.0);
        double density = smoothstep(far);
        if (density <= 0.02) return;

        // Cap: wide, slightly domed disc below the cloud layer.
        double capY = Math.min(cy + 30.0 + 42.0 * far, 176.0);
        double capRadius = 5.0 + 22.0 * far;
        double capThickness = 1.6 + 4.0 * far;
        int capPuffs = (int) Math.round(6.0 + 22.0 * density);
        int capClouds = Math.max(1, capPuffs / 2);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                cx, capY, cz, capClouds, capRadius, capThickness * 0.30, capRadius, 0.001);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                cx, capY + 0.4, cz, capPuffs, capRadius * 0.9, capThickness, capRadius * 0.9, 0.003);
        // Thinner skirt under the cap gives the classic mushroom silhouette.
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                cx, capY - capThickness - 0.8, cz, Math.max(1, capPuffs / 2),
                capRadius * 0.8, 0.7, capRadius * 0.8, 0.002);

        // Stem: a column rising from the crater into the cap.
        double stemBottom = cy + 3.0;
        double stemTop = Math.max(stemBottom + 4.0, capY - capThickness - 3.0);
        double stemHalf = (stemTop - stemBottom) * 0.5;
        double stemCenter = stemBottom + stemHalf;
        int stemPuffs = (int) Math.round(3.0 + 5.0 * density);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                cx, stemCenter, cz, stemPuffs, 1.2 + 1.4 * far, stemHalf, 1.2 + 1.4 * far, 0.002);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                cx, stemBottom + stemHalf * 0.6, cz, Math.max(1, stemPuffs / 2),
                1.0, stemHalf * 0.6, 1.0, 0.003);

        // Faint ashy haze right above the crater when relatively close.
        if (density > 0.10) {
            storyCameraWorld.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                    cx, cy + 6.0 + 8.0 * far, cz, Math.max(1, capClouds / 2),
                    3.0 + 6.0 * far, 1.2, 3.0 + 6.0 * far, 0.002);
        }
    }

    /** Almost invisible green shimmer: literally two or three dust sparks every ~1.5s. */
    private void emitAura() {
        if (storyCameraPos == null || storyCameraWorld == null) return;
        if (storyTicks % 30 != 7) return;
        double cx = storyCameraPos.getX() + 0.5;
        double cy = storyCameraPos.getY() + 0.5;
        double cz = storyCameraPos.getZ() + 0.5;
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != storyCameraWorld) continue;
            if (viewer.squaredDistanceTo(cx, cy, cz) > 48.0 * 48.0) continue;
            int count = 2 + ((storyTicks / 30) % 2); // 2 or 3 particles, never more
            for (int i = 0; i < count; i++) {
                double angle = storyTicks * 1.7 + i * 2.1;
                double radius = 0.55 + 0.12 * Math.sin(storyTicks * 0.31 + i);
                storyCameraWorld.spawnParticles(viewer,
                        i % 2 == 0 ? AURA_DUST_GREEN : AURA_DUST_LIME, true,
                        cx + Math.cos(angle) * radius,
                        cy - 0.18 + 0.35 * Math.abs(Math.sin(storyTicks * 0.19 + i)),
                        cz + Math.sin(angle) * radius, 1, 0.0, 0.0, 0.0, 0.0);
            }
        }
    }

    private static double smoothstep(double value) {
        return value * value * (3.0 - 2.0 * value);
    }

    private void syncPocketBackpacks() {
        for (ServerPlayerEntity subject : server.getPlayerManager().getPlayerList()) {
            boolean hasCamera = hasPocketCamera(subject);
            NbtCompound data = new NbtCompound();
            data.putUuid("player", subject.getUuid());
            data.putBoolean("hasCamera", hasCamera);
            ru.polaroid.story.network.PolaroidPackets.S2C packet =
                    ru.polaroid.story.network.PolaroidPackets.s2c("pocket_backpack", data);
            for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(viewer, packet);
            }
        }
    }

    private static boolean hasPocketCamera(ServerPlayerEntity player) {
        SimpleInventory pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int i = 0; i < pockets.size(); i++) {
            if (pockets.getStack(i).isOf(ModItems.CAMERA)) return true;
        }
        return false;
    }

    private static String directionArrow(ServerPlayerEntity player, double targetX, double targetZ) {
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        float angleToTarget = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float relative = MathHelper.wrapDegrees(angleToTarget - player.getYaw());
        // 8-sector arrow pointing where the player should move/look.
        if (relative >= -22.5f && relative < 22.5f) return "↑";
        if (relative >= 22.5f && relative < 67.5f) return "↗";
        if (relative >= 67.5f && relative < 112.5f) return "→";
        if (relative >= 112.5f && relative < 157.5f) return "↘";
        if (relative >= -67.5f && relative < -22.5f) return "↖";
        if (relative >= -112.5f && relative < -67.5f) return "←";
        if (relative >= -157.5f && relative < -112.5f) return "↙";
        return "↓";
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private void broadcastCountdown(String line) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(Text.literal(line).formatted(Formatting.GOLD), true);
        }
    }

    /**
     * Water impact: meteor punches through water and leaves a hot crater on the bottom.
     * The camera is placed on the crater floor (bottom), not floating on the surface.
     */
    private BlockPos createWaterImpactSurface(ServerWorld world, BlockPos center) {
        int waterTopY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,
                center.getX(), center.getZ()) - 1;
        if (!isWaterAt(world, center.getX(), waterTopY, center.getZ())) {
            for (int y = waterTopY + 3; y >= waterTopY - 6; y--) {
                if (isWaterAt(world, center.getX(), y, center.getZ())) {
                    waterTopY = y;
                    break;
                }
            }
        }
        int floorY = findUnderwaterFloor(world, center.getX(), waterTopY, center.getZ());
        long seed = world.getSeed() ^ center.asLong() ^ 0xA11A5L;

        // Carve impact bowl into the underwater floor and clear water/plants above it.
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int distSq = dx * dx + dz * dz;
                if (distSq > 36) continue;
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                int localFloor = findUnderwaterFloor(world, x, waterTopY, z);
                int depth = distSq <= 4 ? 2 : distSq <= 16 ? 1 : 0;

                for (int y = localFloor + 4; y >= localFloor - depth; y--) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.isInBuildLimit(pos)) continue;
                    BlockState state = world.getBlockState(pos);
                    if (state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER) || state.hasBlockEntity()) continue;
                    // Clear water, plants, loose blocks in the impact column.
                    if (!state.getFluidState().isEmpty() || state.isReplaceable() || !state.isSolidBlock(world, pos)) {
                        world.setBlockState(pos, Blocks.WATER.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }

                // Hot crater floor at bottom.
                BlockPos floorPos = new BlockPos(x, localFloor - depth, z);
                if (world.isInBuildLimit(floorPos)) {
                    BlockState support = world.getBlockState(floorPos);
                    if (!support.isOf(Blocks.BEDROCK) && !support.hasBlockEntity()) {
                        BlockState mat = distSq <= 4 ? Blocks.MAGMA_BLOCK.getDefaultState()
                                : distSq <= 16 ? craterMaterial(dx, dz, 2, seed)
                                : craterMaterial(dx, dz, 20, seed);
                        world.setBlockState(floorPos, mat, Block.NOTIFY_ALL);
                    }
                }
                // Make sure space above camera/floor is water (not buried).
                for (int y = localFloor - depth + 1; y <= localFloor + 2; y++) {
                    BlockPos clear = new BlockPos(x, y, z);
                    if (!world.isInBuildLimit(clear)) continue;
                    BlockState st = world.getBlockState(clear);
                    if (!st.isOf(Blocks.BEDROCK) && !st.hasBlockEntity()) {
                        world.setBlockState(clear, Blocks.WATER.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }
        // Place camera on the bottom crater floor (underwater).
        return new BlockPos(center.getX(), floorY - 2 + 1, center.getZ());
    }

    private static int findUnderwaterFloor(ServerWorld world, int x, int waterTopY, int z) {
        int minY = Math.max(world.getBottomY() + 1, waterTopY - 48);
        for (int y = waterTopY; y >= minY; y--) {
            BlockState state = world.getBlockState(new BlockPos(x, y, z));
            if (state.getFluidState().isIn(FluidTags.WATER) || state.isAir() || state.isReplaceable()) continue;
            return y;
        }
        return Math.max(world.getBottomY() + 1, waterTopY - 1);
    }

    private static boolean isWaterAt(ServerWorld world, int x, int y, int z) {
        if (y < world.getBottomY() || y >= world.getTopY()) return false;
        return world.getBlockState(new BlockPos(x, y, z)).getFluidState().isIn(FluidTags.WATER);
    }

    /** Remove the impact column and carve a shallow bowl that follows the actual ground. */
    private BlockPos createImpactCrater(ServerWorld world, BlockPos center, boolean waterImpact) {
        int extent = CraterGeometry.DEBRIS_RADIUS + 1;
        int width = extent * 2 + 1;
        int[][] surfaceY = new int[width][width];
        long seed = world.getSeed() ^ center.asLong();

        // Sample the real landscape first. The crater now adapts to the terrain
        // around the impact instead of flattening a huge cylinder through it.
        for (int dx = -extent; dx <= extent; dx++) {
            for (int dz = -extent; dz <= extent; dz++) {
                surfaceY[dx + extent][dz + extent] =
                        findTerrainSurface(world, center.getX() + dx, center.getZ() + dz);
            }
        }
        int sum = 0;
        int samples = 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                sum += surfaceY[dx + extent][dz + extent];
                samples++;
            }
        }
        // Average local level: on a slope the bowl sits naturally in the landscape.
        int centerGround = Math.round(sum / (float) samples);
        int centerFloor = centerGround - 2;

        // 1) Terraced bowl, carved only inside the bowl radius. The outer ring of
        // the bowl becomes a one-block-high shelf and the surrounding terrain and
        // rim stay untouched, so the crater sits in the landscape instead of
        // cutting a sheer cylinder through it.
        for (int dx = -CraterGeometry.BOWL_RADIUS; dx <= CraterGeometry.BOWL_RADIUS; dx++) {
            for (int dz = -CraterGeometry.BOWL_RADIUS; dz <= CraterGeometry.BOWL_RADIUS; dz++) {
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist > CraterGeometry.BOWL_RADIUS) continue;
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                // Keep the stair corridor on the south side at full depth.
                boolean stairLane = Math.abs(dx) <= 1 && dz >= 0;
                boolean shelf = !stairLane && dist > CraterGeometry.BOWL_RADIUS - 1.4;
                int floorY = shelf ? centerFloor + 1 : centerFloor;
                int localTop = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z);
                for (int y = floorY + 1; y <= localTop; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.isInBuildLimit(pos)) continue;
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir() || state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)
                            || state.hasBlockEntity()) continue;
                    world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }
                BlockPos floorPos = new BlockPos(x, floorY, z);
                if (world.isInBuildLimit(floorPos)) {
                    BlockState support = world.getBlockState(floorPos);
                    if (!support.isOf(Blocks.BEDROCK) && !support.hasBlockEntity()) {
                        int band = shelf ? 3 : (dist <= 3.5 ? 4 : 2);
                        world.setBlockState(floorPos,
                                craterMaterial(dx, dz, band, seed), Block.NOTIFY_ALL);
                    }
                }
                // Fill under the floor so it never floats above lower terrain.
                for (int y = floorY - 1; y >= floorY - 12; y--) {
                    BlockPos below = new BlockPos(x, y, z);
                    if (!world.isInBuildLimit(below)) break;
                    BlockState belowState = world.getBlockState(below);
                    if (!belowState.isAir() && !belowState.isReplaceable()
                            && belowState.getFluidState().isEmpty()) break;
                    world.setBlockState(below, Blocks.BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
        }

        // 2) Broken lip that follows the existing surface: only a few blocks are
        // placed on top of the terrain, nothing is excavated outside the bowl.
        for (int dx = -CraterGeometry.RIM_RADIUS; dx <= CraterGeometry.RIM_RADIUS; dx++) {
            for (int dz = -CraterGeometry.RIM_RADIUS; dz <= CraterGeometry.RIM_RADIUS; dz++) {
                double dist = Math.sqrt(dx * dx + dz * dz);
                if (dist <= CraterGeometry.BOWL_RADIUS + 0.5 || dist > CraterGeometry.RIM_RADIUS) continue;
                int height = CraterGeometry.rimHeight(dx, dz, seed);
                if (height <= 0) continue;
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                int top = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
                for (int i = 0; i < height; i++) {
                    BlockPos pos = new BlockPos(x, top + i, z);
                    if (!world.isInBuildLimit(pos)) break;
                    BlockState state = world.getBlockState(pos);
                    if (!state.isAir() && !state.isReplaceable()) break;
                    world.setBlockState(pos, craterMaterial(dx, dz, 10, seed), Block.NOTIFY_ALL);
                }
            }
        }

        // 3) Walkable stair path on the south side, starting from the real ground.
        // It stops at dz=3 so the pedestal stands on a flat apron; someone
        // approaching from the south steps down one block off the last stair.
        int pathX = 0;
        int pathStartZ = CraterGeometry.RIM_RADIUS;
        int pathEndZ = 3;
        int topStepY = Math.min(centerGround + 3, Math.max(centerFloor,
                world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,
                        center.getX() + pathX, center.getZ() + pathStartZ) - 1));
        int bottomStepY = centerFloor;
        int totalSteps = Math.max(1, pathStartZ - pathEndZ);
        for (int dz = pathStartZ; dz >= pathEndZ; dz--) {
            int stepIndex = pathStartZ - dz;
            int stepY = Math.round(topStepY + (bottomStepY - topStepY) * (stepIndex / (float) totalSteps));
            int x = center.getX() + pathX;
            int z = center.getZ() + dz;
            for (int wx = -1; wx <= 1; wx++) {
                int px = x + wx;
                BlockPos floorPos = new BlockPos(px, stepY, z);
                if (world.isInBuildLimit(floorPos)) {
                    BlockState support = world.getBlockState(floorPos);
                    if (!support.isOf(Blocks.BEDROCK) && !support.hasBlockEntity()) {
                        world.setBlockState(floorPos, Blocks.POLISHED_BLACKSTONE_BRICKS.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
                for (int y = stepY + 1; y <= stepY + 4; y++) {
                    BlockPos clear = new BlockPos(px, y, z);
                    if (!world.isInBuildLimit(clear)) continue;
                    BlockState st = world.getBlockState(clear);
                    if (!st.isAir() && !st.isOf(Blocks.BEDROCK) && !st.hasBlockEntity()) {
                        world.setBlockState(clear, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
                for (int y = stepY - 1; y >= stepY - 2; y--) {
                    BlockPos below = new BlockPos(px, y, z);
                    if (!world.isInBuildLimit(below)) continue;
                    BlockState belowState = world.getBlockState(below);
                    if (belowState.isAir() || belowState.isReplaceable() || !belowState.getFluidState().isEmpty()) {
                        world.setBlockState(below, Blocks.BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }

        // 4) Raised center pedestal: a visible 1-block column standing on the flat
        // crater floor. The camera prop is placed on top of it (never in the dirt).
        BlockPos pedestalBase = new BlockPos(center.getX(), centerFloor, center.getZ());
        BlockPos pedestalTop = new BlockPos(center.getX(), centerFloor + 1, center.getZ());
        if (world.isInBuildLimit(pedestalBase)) {
            world.setBlockState(pedestalBase, Blocks.POLISHED_BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
        }
        if (world.isInBuildLimit(pedestalTop)) {
            world.setBlockState(pedestalTop, Blocks.POLISHED_BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int y = centerFloor + 2; y <= centerFloor + 6; y++) {
                    BlockPos clear = new BlockPos(center.getX() + dx, y, center.getZ() + dz);
                    if (!world.isInBuildLimit(clear)) continue;
                    BlockState st = world.getBlockState(clear);
                    if (!st.isAir() && !st.isOf(Blocks.BEDROCK) && !st.hasBlockEntity() && !st.isOf(ModBlocks.STORY_CAMERA)) {
                        world.setBlockState(clear, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }

        // 5) Remove water inside the bowl only so it cannot refill immediately.
        for (int dx = -CraterGeometry.BOWL_RADIUS; dx <= CraterGeometry.BOWL_RADIUS; dx++) {
            for (int dz = -CraterGeometry.BOWL_RADIUS; dz <= CraterGeometry.BOWL_RADIUS; dz++) {
                if (dx * dx + dz * dz > CraterGeometry.BOWL_RADIUS * CraterGeometry.BOWL_RADIUS) continue;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int top = Math.max(centerFloor, world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z));
                for (int y = Math.max(world.getBottomY(), centerFloor); y <= top; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.getBlockState(pos).getFluidState().isEmpty()) {
                        world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }
        // Re-assert the pedestal after the water cleanup pass, then clear the
        // space where the camera block will sit.
        world.setBlockState(pedestalBase, Blocks.POLISHED_BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
        world.setBlockState(pedestalTop, Blocks.POLISHED_BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
        for (int y = centerFloor + 2; y <= centerFloor + 6; y++) {
            BlockPos clear = new BlockPos(center.getX(), y, center.getZ());
            BlockState st = world.getBlockState(clear);
            if (!st.isAir() && !st.hasBlockEntity()) {
                world.setBlockState(clear, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
            }
        }

        // 6) Detail: jagged shards of stairs/slabs/blocks poking out of the floor.
        addCraterSpikes(world, center, centerFloor, seed);

        // Camera block sits on the pedestal column (one block above the floor).
        return new BlockPos(center.getX(), centerFloor + 2, center.getZ());
    }

    /** Scattered sharp shards (stairs/slabs/blocks) inside the crater floor. */
    private void addCraterSpikes(ServerWorld world, BlockPos center, int centerFloor, long seed) {
        java.util.Random rng = new java.util.Random(seed ^ 0x5EEDBEEFL);
        Direction[] horizontal = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        int placed = 0;
        for (int attempt = 0; attempt < 64 && placed < 14; attempt++) {
            double angle = rng.nextDouble() * Math.PI * 2.0;
            // Decorate the outer floor ring: inside the four approach lanes and
            // clear of the pedestal/stair corridor.
            double radius = 4.9 + rng.nextDouble() * 1.5;
            int dx = (int) Math.round(Math.cos(angle) * radius);
            int dz = (int) Math.round(Math.sin(angle) * radius);
            // Keep the approach lanes, the stair path and the pedestal area clear.
            if (Math.abs(dx) <= 2 && dz >= 0) continue;
            if (dx * dx + dz * dz > (CraterGeometry.BOWL_RADIUS - 1) * (CraterGeometry.BOWL_RADIUS - 1)) continue;
            BlockPos base = new BlockPos(center.getX() + dx, centerFloor + 1, center.getZ() + dz);
            if (!world.getBlockState(base).isAir()) continue;
            if (!world.getBlockState(base.down()).isSolidBlock(world, base.down())) continue;
            Direction facing = horizontal[rng.nextInt(horizontal.length)];
            int kind = rng.nextInt(4);
            if (kind == 0) {
                world.setBlockState(base, Blocks.BLACKSTONE.getDefaultState(), Block.NOTIFY_ALL);
                BlockPos tip = base.up();
                if (world.getBlockState(tip).isAir()) {
                    world.setBlockState(tip, Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.getDefaultState()
                            .with(StairsBlock.FACING, facing), Block.NOTIFY_ALL);
                }
            } else if (kind == 1) {
                world.setBlockState(base, Blocks.MAGMA_BLOCK.getDefaultState(), Block.NOTIFY_ALL);
                BlockPos tip = base.up();
                if (world.getBlockState(tip).isAir()) {
                    world.setBlockState(tip, Blocks.POLISHED_BLACKSTONE_BRICK_SLAB.getDefaultState(), Block.NOTIFY_ALL);
                }
                BlockPos tip2 = base.up(2);
                if (world.getBlockState(tip2).isAir()) {
                    world.setBlockState(tip2, Blocks.POLISHED_BLACKSTONE_BRICK_SLAB.getDefaultState(), Block.NOTIFY_ALL);
                }
            } else if (kind == 2) {
                world.setBlockState(base, Blocks.OBSIDIAN.getDefaultState(), Block.NOTIFY_ALL);
                BlockPos tip = base.up();
                if (world.getBlockState(tip).isAir()) {
                    world.setBlockState(tip, Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.getDefaultState()
                            .with(StairsBlock.FACING, facing).with(StairsBlock.HALF, BlockHalf.TOP), Block.NOTIFY_ALL);
                }
            } else {
                // Tallest shard: obsidian base, stair blade and a slab tip.
                world.setBlockState(base, Blocks.OBSIDIAN.getDefaultState(), Block.NOTIFY_ALL);
                BlockPos tip = base.up();
                if (world.getBlockState(tip).isAir()) {
                    world.setBlockState(tip, Blocks.POLISHED_BLACKSTONE_BRICK_STAIRS.getDefaultState()
                            .with(StairsBlock.FACING, facing), Block.NOTIFY_ALL);
                }
                BlockPos tip2 = base.up(2);
                if (world.getBlockState(tip2).isAir()) {
                    world.setBlockState(tip2, Blocks.POLISHED_BLACKSTONE_BRICK_SLAB.getDefaultState()
                            .with(net.minecraft.block.SlabBlock.TYPE, net.minecraft.block.enums.SlabType.TOP), Block.NOTIFY_ALL);
                }
            }
            placed++;
        }
    }

    /** Finds soil/stone beneath vegetation and built objects, not the trunk/canopy top. */
    private int findTerrainSurface(ServerWorld world, int x, int z) {
        int top = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z) - 1;
        int min = Math.max(world.getBottomY(), top - 96);
        for (int y = top; y >= min; y--) {
            BlockState state = world.getBlockState(new BlockPos(x, y, z));
            if (state.isIn(BlockTags.DIRT) || state.isIn(BlockTags.BASE_STONE_OVERWORLD)
                    || state.isIn(BlockTags.SAND) || state.isOf(Blocks.GRAVEL)
                    || state.isIn(BlockTags.SNOW) || state.isOf(Blocks.GRASS_BLOCK)
                    || state.isOf(Blocks.MYCELIUM) || state.isOf(Blocks.PODZOL)
                    || state.isOf(Blocks.CLAY) || state.isOf(Blocks.MUD)
                    || state.isOf(Blocks.ICE) || state.isOf(Blocks.PACKED_ICE)
                    || state.isOf(Blocks.BLUE_ICE) || state.isOf(Blocks.SNOW_BLOCK)) {
                return y;
            }
        }
        // Fallback for custom terrain blocks/modded surfaces.
        return world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
    }

    /** Emergency hidden water-stop used only if the falling artifact hits a fluid block. */
    private void sealCraterPerimeter(ServerWorld world, BlockPos center, int[][] surfaceY,
                                     int extent, int centerFloor) {
        for (int dx = -extent; dx <= extent; dx++) {
            for (int dz = -extent; dz <= extent; dz++) {
                if (!CraterGeometry.isSealRingBlock(dx, dz)) continue;
                int localSurface = surfaceY[dx + extent][dz + extent];
                int bottomY = Math.min(centerFloor - 1, localSurface - 3);
                int capY = localSurface + 1;
                for (int y = bottomY; y <= capY; y++) {
                    BlockPos pos = new BlockPos(center.getX() + dx, y, center.getZ() + dz);
                    if (!world.isInBuildLimit(pos)) continue;
                    BlockState current = world.getBlockState(pos);
                    if (current.isOf(Blocks.BEDROCK) || current.isOf(Blocks.BARRIER)
                            || current.hasBlockEntity()) continue;
                    world.setBlockState(pos, Blocks.BARRIER.getDefaultState(), Block.NOTIFY_ALL);
                }
            }
        }
    }

    /** Stratified crater palette: glowing deep core, dark terraces, ashy lip and clods. */
    private BlockState craterMaterial(int dx, int dz, int band, long seed) {
        int hash = Math.floorMod((int) (seed * 31L + dx * 341873128712L
                + dz * 132897987541L + band * 0x9E3779B9L + (long) (dx * dz) * 7L), 32);
        if (band >= 20) {
            // Ejecta clods thrown outside the crater.
            if (hash < 10) return Blocks.BLACKSTONE.getDefaultState();
            if (hash < 18) return Blocks.BASALT.getDefaultState();
            if (hash < 26) return Blocks.NETHERRACK.getDefaultState();
            if (hash < 30) return Blocks.CRYING_OBSIDIAN.getDefaultState();
            return Blocks.MAGMA_BLOCK.getDefaultState();
        }
        if (band >= 10) {
            // Raised, broken crater lip.
            if (hash < 9) return Blocks.BLACKSTONE.getDefaultState();
            if (hash < 16) return Blocks.BASALT.getDefaultState();
            if (hash < 22) return Blocks.NETHERRACK.getDefaultState();
            if (hash < 27) return Blocks.POLISHED_BLACKSTONE_BRICKS.getDefaultState();
            if (hash < 30) return Blocks.OBSIDIAN.getDefaultState();
            return Blocks.MAGMA_BLOCK.getDefaultState();
        }
        if (band >= 4) {
            // Glowing deepest floor around the impact point.
            if (hash < 9) return Blocks.MAGMA_BLOCK.getDefaultState();
            if (hash < 15) return Blocks.CRYING_OBSIDIAN.getDefaultState();
            if (hash < 22) return Blocks.BLACKSTONE.getDefaultState();
            if (hash < 28) return Blocks.POLISHED_BLACKSTONE_BRICKS.getDefaultState();
            return Blocks.OBSIDIAN.getDefaultState();
        }
        if (band == 3) {
            if (hash < 8) return Blocks.NETHERRACK.getDefaultState();
            if (hash < 15) return Blocks.BLACKSTONE.getDefaultState();
            if (hash < 21) return Blocks.BASALT.getDefaultState();
            if (hash < 25) return Blocks.MAGMA_BLOCK.getDefaultState();
            if (hash < 29) return Blocks.CRYING_OBSIDIAN.getDefaultState();
            return Blocks.OBSIDIAN.getDefaultState();
        }
        if (band == 2) {
            if (hash < 10) return Blocks.BLACKSTONE.getDefaultState();
            if (hash < 18) return Blocks.BASALT.getDefaultState();
            if (hash < 24) return Blocks.NETHERRACK.getDefaultState();
            if (hash < 29) return Blocks.CRYING_OBSIDIAN.getDefaultState();
            return Blocks.POLISHED_BLACKSTONE_BRICKS.getDefaultState();
        }
        // Shallow outer terrace.
        if (hash < 12) return Blocks.NETHERRACK.getDefaultState();
        if (hash < 20) return Blocks.BLACKSTONE.getDefaultState();
        if (hash < 26) return Blocks.BASALT.getDefaultState();
        if (hash < 30) return Blocks.OBSIDIAN.getDefaultState();
        return Blocks.MAGMA_BLOCK.getDefaultState();
    }

    private boolean isCraterFootprintDry(World world, int centerX, int centerZ) {
        int radius = CraterGeometry.RIM_RADIUS;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                int x = centerX + dx, z = centerZ + dz;
                int surfaceY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                if (!world.getBlockState(new BlockPos(x, surfaceY, z)).getFluidState().isEmpty()) return false;
                if (dx * dx + dz * dz <= CraterGeometry.BOWL_RADIUS * CraterGeometry.BOWL_RADIUS) {
                    for (int depth = 1; depth <= CraterGeometry.MAX_DEPTH; depth++) {
                        if (!world.getBlockState(new BlockPos(x, surfaceY - depth, z)).getFluidState().isEmpty()) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private boolean isWaterImpactFootprint(World world, int centerX, int centerZ) {
        int radius = 4;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radius * radius) continue;
                int x = centerX + dx, z = centerZ + dz;
                int surfaceY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                if (!world.getBlockState(new BlockPos(x, surfaceY, z)).getFluidState().isIn(FluidTags.WATER)) {
                    return false;
                }
            }
        }
        return true;
    }

    private BlockPos findDryLanding(World world, int preferredX, int preferredZ) {
        // Search outward in a coarse spiral (then inspect every block in each sample
        // cell) so a shoreline is found without generating a dense ring of terrain.
        for (int radius = 0; radius <= 128; radius += 4) {
            for (int dx = -radius; dx <= radius; dx += 4) {
                for (int dz = -radius; dz <= radius; dz += 4) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) < radius - 3) continue;
                    for (int ox = 0; ox < 4; ox++) {
                        for (int oz = 0; oz < 4; oz++) {
                            int x = preferredX + dx + ox, z = preferredZ + dz + oz;
                            int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                            BlockPos pos = new BlockPos(x, y, z);
                            BlockState ground = world.getBlockState(pos);
                            BlockState feet = world.getBlockState(pos.up());
                            BlockState head = world.getBlockState(pos.up(2));
                            if (!ground.isAir() && ground.getFluidState().isEmpty() && !ground.hasBlockEntity()
                                    && !ground.isOf(Blocks.BEDROCK) && !ground.isOf(Blocks.BARRIER)
                                    && feet.getFluidState().isEmpty() && head.getFluidState().isEmpty()
                                    && isCraterFootprintDry(world, x, z)) {
                                return pos;
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private void updateMeteorTicket(ServerWorld world, BlockPos position) {
        ChunkPos next = new ChunkPos(position);
        if (world == meteorTicketWorld && next.equals(meteorTicketPos)) return;
        releaseMeteorTicket();
        meteorTicketWorld = world;
        meteorTicketPos = next;
        world.getChunkManager().addTicket(METEOR_TICKET, next, 31, next);
    }

    private void releaseMeteorTicket() {
        if (meteorTicketWorld != null && meteorTicketPos != null) {
            meteorTicketWorld.getChunkManager().removeTicket(METEOR_TICKET, meteorTicketPos, 31, meteorTicketPos);
        }
        meteorTicketWorld = null;
        meteorTicketPos = null;
    }

    private void spawnFallingCamera() {
        if (initiator == null || initiator.isDisconnected()) {
            startedThisRun = false;
            return;
        }
        World world = initiator.getServerWorld();
        Vec3d base = initiator.getPos();
        // Select a landing inside the requested 500–800 block circle. Both dry
        // land (with crater clearance) and open water (with a surface platform)
        // are valid destinations; lava and unsafe shorelines are excluded.
        BlockPos landing = null;
        boolean waterLanding = false;
        // Keep synchronous terrain sampling bounded: loading distant chunks during
        // one server tick causes visible freezes and "chunks not loading" on clients.
        // 20 attempts is enough for a random annulus and keeps worldgen work small.
        for (int attempt = 0; attempt < 20 && landing == null; attempt++) {
            double angle = world.random.nextDouble() * Math.PI * 2.0;
            // Tiny inset so block rounding can never push the landing centre
            // outside the requested 500-800 block annulus.
            double radius = 501.0 + world.random.nextDouble() * 298.0;
            int x = (int) Math.floor(base.x + Math.cos(angle) * radius);
            int z = (int) Math.floor(base.z + Math.sin(angle) * radius);
            world.getChunk(x >> 4, z >> 4);
            int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
            BlockPos candidate = new BlockPos(x, y, z);
            BlockState ground = world.getBlockState(candidate);
            boolean inWater = ground.getFluidState().isIn(FluidTags.WATER);
            if (ground.isAir() || !ground.getFluidState().isEmpty()
                    || ground.hasBlockEntity() || ground.isOf(Blocks.BEDROCK) || ground.isOf(Blocks.BARRIER)) continue;
            if (!world.getBlockState(candidate.up()).getFluidState().isEmpty()
                    || !world.getBlockState(candidate.up(2)).getFluidState().isEmpty()) continue;
            if (inWater) continue; // never land in water
            boolean clearOfPlayers = true;
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                if (player.getServerWorld() == world && player.squaredDistanceTo(x + 0.5, y + 0.5, z + 0.5)
                        < 500.0 * 500.0) {
                    clearOfPlayers = false;
                    break;
                }
            }
            boolean safeFootprint = isCraterFootprintDry(world, x, z);
            if (clearOfPlayers && safeFootprint) {
                landing = candidate;
                waterLanding = false;
            }
        }
        if (landing == null) {
            storyStarted = false;
            startedThisRun = false;
            save();
            initiator.sendMessage(Text.literal("Не нашлось безопасного места в радиусе 500–800 блоков. Запусти команду ещё раз.")
                    .formatted(Formatting.RED), false);
            return;
        }
        plannedLanding = landing.toImmutable();
        plannedWaterLanding = waterLanding;
        double dx = landing.getX() + 0.5 - base.x;
        double dz = landing.getZ() + 0.5 - base.z;
        // Keep the artifact inside the loaded area, but start it far above the
        // terrain. The slow diagonal descent guarantees a visible, deliberate
        // flight rather than an almost-immediate landing after /start.
        double x = base.x;
        double z = base.z;
        int groundY = landing.getY() + 1;
        ItemStack stack = new ItemStack(ModItems.CAMERA);
        stack.set(net.minecraft.component.DataComponentTypes.CUSTOM_NAME,
                Text.literal(ARTIFACT_NAME).formatted(Formatting.GOLD));
        NbtCompound data = new NbtCompound();
        data.putBoolean("polaroid_story_artifact", true);
        data.putFloat("story_tilt_z", (world.random.nextBoolean() ? 1.0f : -1.0f)
                * (38.0f + world.random.nextFloat() * 16.0f));
        data.putFloat("story_tilt_x", -18.0f + world.random.nextFloat() * 36.0f);
        stack.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA,
                net.minecraft.component.type.NbtComponent.of(data));
        // Start below the vanilla cloud layer (y=192) so clouds can never hide
        // the meteor; still high enough to be visible across the sky.
        double spawnHeight = Math.min(groundY + 220.0, 187.0);
        // On very high terrain keep a small gap above the ground, but still
        // prefer staying below the cloud layer whenever the terrain allows it.
        if (spawnHeight < groundY + 24.0) {
            spawnHeight = Math.min(groundY + 24.0, 188.0);
            if (spawnHeight < groundY + 4.0) spawnHeight = groundY + 4.0;
        }
        flightStart = new Vec3d(x, spawnHeight, z);
        flightTarget = new Vec3d(landing.getX() + 0.5, groundY, landing.getZ() + 0.5);
        flightTicks = 0;
        fallingCamera = new ItemEntity(world, x, spawnHeight, z, stack);
        fallingCamera.setCustomNameVisible(true);
        fallingCamera.setPickupDelayInfinite();
        fallingCamera.setNeverDespawn();
        // The flight is scripted: no vanilla gravity, drag or fire may pull the
        // artifact off its line or destroy it while it passes through terrain.
        fallingCamera.setNoGravity(true);
        fallingCamera.setInvulnerable(true);
        fallingVelocityX = (flightTarget.x - flightStart.x) / FLIGHT_DURATION_TICKS;
        fallingVelocityY = (flightTarget.y - flightStart.y) / FLIGHT_DURATION_TICKS;
        fallingVelocityZ = (flightTarget.z - flightStart.z) / FLIGHT_DURATION_TICKS;
        fallingCamera.setVelocity(fallingVelocityX, fallingVelocityY, fallingVelocityZ);
        world.spawnEntity(fallingCamera);
        updateMeteorTicket((ServerWorld) world, BlockPos.ofFloored(x, spawnHeight, z));
        impactPlayed = false;
        arrivedPlayers.clear();
    }

    private boolean isStoryCamera(ItemEntity item) {
        ItemStack stack = item.getStack();
        if (!stack.isOf(ModItems.CAMERA)) return false;
        net.minecraft.component.type.NbtComponent customData =
                stack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
        return customData != null && customData.copyNbt().getBoolean("polaroid_story_artifact");
    }

    public static void claimStoryCamera(ServerPlayerEntity collector, BlockPos cameraPos) {
        StoryCampaign campaign = active;
        if (campaign == null || campaign.server != collector.getServer()
                || campaign.cameraGranted || !campaign.storyStarted) return;
        campaign.startCameraCutsceneOrManager(collector.getServerWorld(), cameraPos);
    }

    public static void beginStoryCameraCutscene(ServerPlayerEntity player, BlockPos cameraPos) {
        StoryCampaign campaign = active;
        if (campaign == null || campaign.server != player.getServer()
                || campaign.cameraGranted || !campaign.storyStarted) return;
        campaign.startCameraCutsceneOrManager(player.getServerWorld(), cameraPos);
    }

    private void startCameraCutsceneOrManager(ServerWorld world, BlockPos cameraPos) {
        if (cameraCutsceneActive || cameraGranted || !storyStarted || MeteorCutsceneManager.isBusy()) return;
        // Void-copy flow disabled for stability (chunk-loading freeze). Use in-world cutscene.
        startCameraCutscene(world, cameraPos);
    }

    public static boolean isCameraCutsceneActive() {
        return (active != null && active.cameraCutsceneActive) || MeteorCutsceneManager.isBusy();
    }

    /** True while story items must not be dropped: during the cutscene and shortly after. */
    public static boolean isStoryItemDropLocked() {
        StoryCampaign campaign = active;
        if (campaign == null) return MeteorCutsceneManager.isBusy();
        return campaign.cameraCutsceneActive || campaign.storyItemDropLockTicks > 0
                || MeteorCutsceneManager.isBusy();
    }

    /**
     * Used by test task commands (e.g. {@code /polaroid task sleep}) to skip
     * the meteor intro and make sure players have the starter mod items.
     */
    public static void markCameraGrantedAndGiveItems(ServerPlayerEntity initiator) {
        StoryCampaign campaign = active;
        if (campaign == null) return;
        campaign.releaseMeteorTicket();
        if (campaign.fallingCamera != null && !campaign.fallingCamera.isRemoved()) {
            campaign.fallingCamera.discard();
            campaign.fallingCamera = null;
        }
        campaign.countdownTicks = 0;
        campaign.storyStarted = false;
        campaign.startedThisRun = false;
        campaign.cameraCutsceneActive = false;
        campaign.storyCameraPos = null;
        campaign.storyCameraWorld = null;
        campaign.cameraGranted = true;
        campaign.save();
        for (ServerPlayerEntity player : campaign.server.getPlayerManager().getPlayerList()) {
            campaign.grantTo(player);
        }
        if (initiator != null) campaign.grantTo(initiator);
    }

    public static void grantAfterMeteorCutscene() {
        StoryCampaign campaign = active;
        if (campaign == null || campaign.cameraGranted || !campaign.storyStarted) return;
        ServerWorld world = campaign.storyCameraWorld;
        BlockPos pos = campaign.storyCameraPos;
        if (world == null || pos == null) {
            // fallback: use any player as collector context
            if (!campaign.server.getPlayerManager().getPlayerList().isEmpty()) {
                ServerPlayerEntity any = campaign.server.getPlayerManager().getPlayerList().get(0);
                campaign.grantStoryCameraToAll(any, any.getServerWorld(), any.getBlockPos());
            }
            return;
        }
        ServerPlayerEntity collector = campaign.server.getPlayerManager().getPlayerList().isEmpty() ? null : campaign.server.getPlayerManager().getPlayerList().get(0);
        if (collector != null) {
            campaign.grantStoryCameraToAll(collector, world, pos);
        }
    }

    private void startCameraCutscene(ServerWorld world, BlockPos cameraPos) {
        if (cameraCutsceneActive || cameraGranted || !storyStarted) return;
        if (MeteorCutsceneManager.isBusy()) return;
        cameraCutsceneActive = true;
        cameraCutsceneTicks = 0;
        cameraCutsceneWorld = world;
        cameraCutscenePos = cameraPos.toImmutable();
        cameraCutsceneCameraRemoved = false;
        cameraCutsceneTeleported = false;

        // Fade to black first ("fade_in" darkens the screen). Teleport + cutscene
        // packets are sent a few ticks later, while the screen is already dark.
        sendCinematicFade("fade_in", 10);
        world.playSound(null, cameraPos, SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME,
                SoundCategory.PLAYERS, 0.9f, 0.9f);
    }

    /** Teleports every online player to the crater and starts the shared timeline. */
    private void teleportCutscenePlayers() {
        ServerWorld world = cameraCutsceneWorld;
        BlockPos cameraPos = cameraCutscenePos;
        if (world == null || cameraPos == null) return;

        java.util.List<ServerPlayerEntity> players = new ArrayList<>(server.getPlayerManager().getPlayerList());
        for (int i = 0; i < players.size(); i++) {
            ServerPlayerEntity player = players.get(i);
            Vec3d spot = cutsceneSpot(world, cameraPos, i, players.size());
            float yaw = (float) Math.toDegrees(Math.atan2(-(cameraPos.getX() + 0.5 - spot.x),
                    (cameraPos.getZ() + 0.5 - spot.z)));
            if (player.getServerWorld() != world) {
                player.teleport(world, spot.x, spot.y, spot.z, yaw, 10.0f);
            } else {
                player.requestTeleport(spot.x, spot.y, spot.z);
                player.setYaw(yaw);
                player.setBodyYaw(yaw);
                player.setHeadYaw(yaw);
                player.setPitch(10.0f);
            }
            player.fallDistance = 0.0f;
            player.setVelocity(Vec3d.ZERO);
        }

        NbtCompound data = new NbtCompound();
        data.putInt("x", cameraPos.getX());
        data.putInt("y", cameraPos.getY());
        data.putInt("z", cameraPos.getZ());
        data.putInt("duration", 220);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
                    ru.polaroid.story.network.PolaroidPackets.s2c("story_camera_cutscene", data));
        }
        // Fade back in from black ("fade_out" lightens the screen).
        sendCinematicFade("fade_out", 10);
    }

    private void sendCinematicFade(String mode, int durationTicks) {
        NbtCompound data = new NbtCompound();
        data.putString("mode", mode);
        data.putInt("duration", durationTicks);
        ru.polaroid.story.network.PolaroidPackets.S2C packet =
                ru.polaroid.story.network.PolaroidPackets.s2c("cutscene_cinematic", data);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
        }
    }

    private Vec3d cutsceneSpot(ServerWorld world, BlockPos cameraPos, int index, int total) {
        // Place players on opposite sides so they approach from different directions.
        double[] angles = new double[] { Math.PI / 2.0, -Math.PI / 2.0, 0.0, Math.PI };
        double angle = angles[index % angles.length];
        double radius = 4.6; // same distance so they arrive together
        for (int attempt = 0; attempt < 10; attempt++) {
            double r = radius + attempt * 0.3;
            int x = MathHelper.floor(cameraPos.getX() + 0.5 + Math.cos(angle) * r);
            int z = MathHelper.floor(cameraPos.getZ() + 0.5 + Math.sin(angle) * r);
            int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos floor = new BlockPos(x, y - 1, z);
            BlockState state = world.getBlockState(floor);
            if (!state.isAir() && state.getFluidState().isEmpty()) {
                return new Vec3d(x + 0.5, y, z + 0.5);
            }
        }
        // Fallback: opposite sides at fixed offsets.
        if (index % 2 == 0) return new Vec3d(cameraPos.getX() + 0.5, cameraPos.getY() + 1.0, cameraPos.getZ() + 4.5);
        return new Vec3d(cameraPos.getX() + 0.5, cameraPos.getY() + 1.0, cameraPos.getZ() - 3.5);
    }

    private void finishCameraCutscene() {
        if (!cameraCutsceneActive) return;
        ServerWorld world = cameraCutsceneWorld;
        BlockPos pos = cameraCutscenePos;
        cameraCutsceneActive = false;
        cameraCutsceneTicks = 0;
        cameraCutsceneWorld = null;
        cameraCutscenePos = null;
        cameraCutsceneCameraRemoved = false;
        cameraCutsceneTeleported = false;
        // Keep the freshly granted story items protected for a few seconds.
        storyItemDropLockTicks = 100;
        // Fade smoothly back from black instead of snapping the overlay away.
        sendCinematicFade("fade_out", 12);
        if (world == null || pos == null) return;
        // Use any online player as the collector context for messaging.
        ServerPlayerEntity collector = null;
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (player.getServerWorld() == world) {
                collector = player;
                break;
            }
        }
        if (collector == null && !server.getPlayerManager().getPlayerList().isEmpty()) {
            collector = server.getPlayerManager().getPlayerList().get(0);
        }
        if (collector != null) {
            grantStoryCameraToAll(collector, world, pos);
        }
    }

    private void grantStoryCameraToAll(ServerPlayerEntity collector, ServerWorld world, BlockPos cameraPos) {
        if (cameraGranted || !storyStarted) return;
        cameraGranted = true;
        storyStarted = false;
        startedThisRun = false;
        storyCameraPos = null;
        storyCameraWorld = null;
        if (world.getBlockState(cameraPos).isOf(ModBlocks.STORY_CAMERA)) {
            world.setBlockState(cameraPos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
        }
        save();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            grantTo(player);
            // Shared pickup presentation: each client displays the camera model in
            // the same centered floating-item animation, not the vanilla totem sprite.
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
                    ru.polaroid.story.network.PolaroidPackets.s2c("story_camera_pickup", new NbtCompound()));
            player.sendMessage(Text.literal(player == collector
                            ? "Ты поднял камеру. История начинается…"
                            : collector.getGameProfile().getName() + " поднял камеру. История начинается…")
                    .formatted(Formatting.GOLD), true);
        }
        world.playSound(null, cameraPos, SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP,
                SoundCategory.PLAYERS, 1.5f, 1.2f);
    }

    private void grantTo(ServerPlayerEntity player) {
        giveIfMissing(player, ModItems.CAMERA);
        giveIfMissing(player, ModItems.ALBUM);
    }

    private void giveIfMissing(ServerPlayerEntity player, net.minecraft.item.Item item) {
        ItemStack stack = new ItemStack(item);
        if (player.getInventory().contains(stack)) return;
        SimpleInventory pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int slot = 0; slot < pockets.size(); slot++) {
            if (pockets.getStack(slot).isOf(item)) return;
        }
        player.giveItemStack(stack);
    }

    private void removeStarterItems(ServerPlayerEntity player) {
        PlayerInventory inventory = player.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isOf(ModItems.CAMERA) || stack.isOf(ModItems.ALBUM)) inventory.setStack(slot, ItemStack.EMPTY);
        }
        SimpleInventory pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int slot = 0; slot < pockets.size(); slot++) {
            ItemStack stack = pockets.getStack(slot);
            if (stack.isOf(ModItems.CAMERA) || stack.isOf(ModItems.ALBUM)) {
                pockets.setStack(slot, ItemStack.EMPTY);
            }
        }
    }

    private void load() {
        try {
            if (!Files.exists(stateFile)) return;
            JsonObject json = JsonParser.parseString(Files.readString(stateFile)).getAsJsonObject();
            cameraGranted = json.has("cameraGranted") && json.get("cameraGranted").getAsBoolean();
            storyStarted = json.has("storyStarted") && json.get("storyStarted").getAsBoolean();
            if (!cameraGranted && json.has("cameraX") && json.has("cameraDimension")) {
                storyCameraPos = new BlockPos(json.get("cameraX").getAsInt(),
                        json.get("cameraY").getAsInt(), json.get("cameraZ").getAsInt());
                String dimension = json.get("cameraDimension").getAsString();
                for (ServerWorld candidate : server.getWorlds()) {
                    if (candidate.getRegistryKey().getValue().toString().equals(dimension)) {
                        storyCameraWorld = candidate;
                        break;
                    }
                }
                if (storyCameraWorld == null || (storyCameraWorld.isChunkLoaded(storyCameraPos)
                        && !storyCameraWorld.getBlockState(storyCameraPos).isOf(ModBlocks.STORY_CAMERA))) {
                    storyCameraPos = null;
                    storyCameraWorld = null;
                }
            }
            // A server restart cannot resume the in-flight ItemEntity or its
            // countdown. If no landed camera block was persisted, clear the stale
            // in-progress marker so the player can start the intro again.
            if (storyStarted && !cameraGranted && storyCameraPos == null) {
                storyStarted = false;
                save();
                PolaroidStoryMod.LOGGER.info("Reset interrupted story intro; it can be started again");
            }
        } catch (Exception exception) {
            PolaroidStoryMod.LOGGER.warn("Could not load story progression: {}", exception.toString());
        }
    }

    private void save() {
        try {
            Files.createDirectories(stateFile.getParent());
            JsonObject json = new JsonObject();
            json.addProperty("cameraGranted", cameraGranted);
            json.addProperty("storyStarted", storyStarted);
            if (storyCameraPos != null && storyCameraWorld != null) {
                json.addProperty("cameraX", storyCameraPos.getX());
                json.addProperty("cameraY", storyCameraPos.getY());
                json.addProperty("cameraZ", storyCameraPos.getZ());
                json.addProperty("cameraDimension", storyCameraWorld.getRegistryKey().getValue().toString());
            }
            Files.writeString(stateFile, json.toString());
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.error("Could not save story progression", exception);
        }
    }
}
