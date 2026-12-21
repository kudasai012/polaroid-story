package ru.polaroid.story;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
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
import net.minecraft.world.RaycastContext;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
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
    /** ~80 seconds of descent; the artifact follows an exact scripted line. */
    private static final int FLIGHT_DURATION_TICKS = 1600;
    private static final ChunkTicketType<ChunkPos> METEOR_TICKET = ChunkTicketType.create(
            "polaroid_story_meteor", Comparator.comparingLong(ChunkPos::toLong));
    // Sky dust after impact: full cloud while the viewer is far away, fading out
    // and settling down toward the crater as the viewer gets close.
    private static final double SKY_DUST_NEAR = 70.0;
    private static final double SKY_DUST_FAR = 650.0;
    private static final double SKY_DUST_MAX_DISTANCE = 2000.0;
    // Bright green aura around the landed camera object.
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
    private boolean forcedBlockImpact;
    private int storyTicks;
    private BlockPos storyCameraPos;
    private ServerWorld storyCameraWorld;
    private final Set<UUID> arrivedPlayers = new HashSet<>();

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
            if (active != null && active.server == server) active.tick();
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (active == null || active.server != server) return;
            ServerPlayerEntity player = handler.player;
            if (active.cameraGranted) active.grantTo(player);
            else active.removeStarterItems(player);
        });
        // The airborne prop is only a visual cutscene entity. Interaction is handled
        // by the stationary StoryCameraBlock placed when it lands.
    }

    public static int start(ServerPlayerEntity initiator) {
        StoryCampaign campaign = active;
        if (campaign == null || campaign.cameraGranted || campaign.storyStarted || campaign.startedThisRun) return 0;
        campaign.storyStarted = true;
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
        if (countdownTicks > 0) {
            countdownTicks--;
            if (countdownTicks == 40) broadcastCountdown("2…");
            if (countdownTicks == 20) broadcastCountdown("1…");
            if (countdownTicks == 0) spawnFallingCamera();
        }
        if (fallingCamera != null && !fallingCamera.isRemoved() && !fallingCamera.isOnGround()
                && !fallingCamera.isTouchingWater()
                && fallingCamera.getWorld() instanceof ServerWorld serverWorld) {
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
            // Stop at the first collidable block along this flight segment. This makes
            // the impact point the tree/building hit rather than allowing the visual
            // prop to tunnel through it on its way to the planned landing.
            BlockHitResult obstruction = progress < 1.0 && to.distanceTo(from) > 1.0E-4
                    ? serverWorld.raycast(new RaycastContext(from, to,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, fallingCamera))
                    : null;
            Vec3d hit = obstruction != null && obstruction.getType() == HitResult.Type.BLOCK
                    ? obstruction.getPos() : null;
            // A premature collision must not pull the impact out of the requested
            // 500-800 block circle; in that case the artifact continues to the
            // planned landing, which is guaranteed to be in range and safe.
            double hitDistance = hit == null || flightStart == null
                    ? Double.NaN : Math.hypot(hit.x - flightStart.x, hit.z - flightStart.z);
            if (hit != null && hitDistance >= 500.0 && hitDistance <= 800.0) {
                PolaroidStoryMod.LOGGER.info("Story meteor collided with {} at {}",
                        serverWorld.getBlockState(obstruction.getBlockPos()).getBlock(), obstruction.getBlockPos());
                fallingCamera.setPosition(hit.x, hit.y, hit.z);
                fallingCamera.setVelocity(Vec3d.ZERO);
                fallingCamera.setOnGround(true);
                forcedBlockImpact = true;
            } else {
                // Drive the artifact along an exact scripted diagonal line toward the
                // planned landing. Positioning directly (instead of re-applying item
                // velocity, which vanilla drag/gravity would shorten by ~2%) keeps
                // the final point precisely inside the 500-800 block circle and on
                // the planned water/land column.
                fallingCamera.setPosition(to.x, to.y, to.z);
                fallingCamera.setVelocity(Vec3d.ZERO);
            }
            emitFlightTrail(serverWorld, fallingCamera.getPos());
        }
        boolean reachesWaterSurface = fallingCamera != null && !fallingCamera.isRemoved()
                && plannedWaterLanding && plannedLanding != null
                && fallingCamera.getY() <= plannedLanding.getY() + 1.5
                && Math.pow(fallingCamera.getX() - plannedLanding.getX() - 0.5, 2)
                + Math.pow(fallingCamera.getZ() - plannedLanding.getZ() - 0.5, 2) < 9.0;
        boolean waterImpact = fallingCamera != null && !fallingCamera.isRemoved()
                && (fallingCamera.isTouchingWater() || reachesWaterSurface);
        if (fallingCamera != null && !fallingCamera.isRemoved()
                && (fallingCamera.isOnGround() || waterImpact || forcedBlockImpact) && !impactPlayed) {
            impactPlayed = true;
            World world = fallingCamera.getWorld();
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
     * Dense neutral smoke around the falling artifact plus a broad plume that
     * climbs from the artifact into the sky for the whole flight. Nothing here
     * is anchored to the future crater; the sky dust after landing is separate.
     */
    private void emitFlightTrail(ServerWorld world, Vec3d trail) {
        if (storyTicks % 2 != 0) return;
        boolean columnTick = storyTicks % 4 == 0;
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != world) continue;
            // Neutral smoke-only trail: avoid blue sky/fire/portal particles
            // that make the effect look tinted to observers at range.
            world.spawnParticles(viewer, ParticleTypes.SMOKE, true,
                    trail.x, trail.y, trail.z, 16, 0.42, 0.42, 0.42, 0.012);
            world.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                    trail.x, trail.y - 0.3, trail.z, 32, 1.2, 1.05, 1.2, 0.016);
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                    trail.x, trail.y - 0.15, trail.z, 24, 1.0, 1.0, 1.0, 0.010);
            world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                    trail.x, trail.y - 0.4, trail.z, 3, 0.7, 1.1, 0.7, 0.006);
            if (columnTick) {
                // The plume starts at the artifact and widens as it climbs; upper
                // layers lag slightly behind the diagonal flight path.
                for (int height = 4; height <= 88; height += 7) {
                    double progress = height / 88.0;
                    double spread = 0.65 + 1.55 * progress;
                    double driftX = -fallingVelocityX * height * 0.7;
                    double driftZ = -fallingVelocityZ * height * 0.7;
                    world.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                            trail.x + driftX, trail.y + height, trail.z + driftZ, 3,
                            spread, 1.15, spread, 0.012);
                    world.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                            trail.x + driftX, trail.y + height + 1.5, trail.z + driftZ, 2,
                            spread * 0.8, 1.0, spread * 0.8, 0.008);
                }
            }
            if (storyTicks % 10 == 0) {
                world.spawnParticles(viewer, ParticleTypes.FLASH, true,
                        trail.x, trail.y + 0.15, trail.z, 1, 0.0, 0.0, 0.0, 0.0);
            }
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
                } else if (!arrivedPlayers.contains(viewer.getUuid())) {
                    viewer.sendMessage(Text.literal("Упал неопознанный объект — "
                                    + Math.round(meters) + " метров до него")
                            .formatted(Formatting.YELLOW), true);
                }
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
     * Lingering dust/smoke left in the sky after the impact. For a distant viewer
     * it is a wide, high cloud above the crater; as the viewer approaches, the
     * cloud thins out, drops lower and contracts toward the crater, vanishing
     * from the sky at close range.
     */
    private void emitSkyDust(ServerPlayerEntity viewer) {
        double centerX = storyCameraPos.getX() + 0.5;
        double centerY = storyCameraPos.getY() + 0.5;
        double centerZ = storyCameraPos.getZ() + 0.5;
        double distance = Math.sqrt(viewer.squaredDistanceTo(centerX, viewer.getY(), centerZ));
        if (distance > SKY_DUST_MAX_DISTANCE) return;
        double far = clamp((distance - SKY_DUST_NEAR) / (SKY_DUST_FAR - SKY_DUST_NEAR), 0.0, 1.0);
        double density = smoothstep(far);
        if (density <= 0.02) return;

        double cloudY = centerY + 14.0 + 72.0 * far;
        double spreadXZ = 5.0 + 44.0 * far;
        double spreadY = 2.5 + 10.0 * far;
        int count = (int) Math.round(4.0 + 16.0 * density);
        int large = Math.max(1, (int) Math.round(count * 0.35));
        int cosy = Math.max(1, (int) Math.round(count * 0.45));
        int signal = Math.max(1, (int) Math.round(count * 0.20));
        // Cloud/dust body hovering in the sky above the crater.
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                centerX, cloudY, centerZ, large, spreadXZ, spreadY * 0.4, spreadXZ, 0.002);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                centerX, cloudY, centerZ, large, spreadXZ, spreadY, spreadXZ, 0.004);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                centerX, cloudY + 2.0, centerZ, cosy, spreadXZ * 0.9, spreadY, spreadXZ * 0.9, 0.003);
        storyCameraWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                centerX, cloudY + 4.0, centerZ, signal, spreadXZ * 0.8, spreadY, spreadXZ * 0.8, 0.002);
        // Lower drifting haze that reaches down toward the crater as the viewer
        // gets closer (still outside the close-range fade radius).
        if (density > 0.12) {
            double hazeY = centerY + 5.0 + 14.0 * far;
            storyCameraWorld.spawnParticles(viewer, ParticleTypes.CLOUD, true,
                    centerX, hazeY, centerZ, Math.max(1, large / 2),
                    spreadXZ * 0.55, 1.6, spreadXZ * 0.55, 0.003);
        }
    }

    /** Bright green ring/helix aura around the landed camera object. */
    private void emitAura() {
        double cx = storyCameraPos.getX() + 0.5;
        double cy = storyCameraPos.getY() + 0.5;
        double cz = storyCameraPos.getZ() + 0.5;
        boolean helixTick = storyTicks % 2 == 0;
        boolean sparkleTick = storyTicks % 4 == 0;
        boolean waveTick = storyTicks % 16 == 0;
        if (!helixTick && !sparkleTick && !waveTick) return;
        for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
            if (viewer.getServerWorld() != storyCameraWorld) continue;
            if (viewer.squaredDistanceTo(cx, cy, cz) > 64.0 * 64.0) continue;
            if (helixTick) {
                double phase = storyTicks * 0.16;
                // Double helix of green dust rising around the camera.
                for (int i = 0; i < 10; i++) {
                    double angle = phase + i * (Math.PI * 2.0 / 10.0);
                    double radius = 0.95 + 0.10 * Math.sin(phase * 0.7 + i);
                    double rise = ((i * 0.13 + storyTicks * 0.018) % 1.45);
                    storyCameraWorld.spawnParticles(viewer,
                            i % 2 == 0 ? AURA_DUST_GREEN : AURA_DUST_LIME, true,
                            cx + Math.cos(angle) * radius, cy - 0.35 + rise,
                            cz + Math.sin(angle) * radius, 1, 0.0, 0.0, 0.0, 0.0);
                }
                // Counter-rotating inner ring hugging the object base.
                for (int i = 0; i < 6; i++) {
                    double angle = -phase * 0.8 + i * (Math.PI * 2.0 / 6.0);
                    double radius = 0.7 + 0.08 * Math.cos(phase + i);
                    storyCameraWorld.spawnParticles(viewer, AURA_DUST_GREEN, true,
                            cx + Math.cos(angle) * radius,
                            cy - 0.25 + 0.06 * Math.sin(phase + i),
                            cz + Math.sin(angle) * radius, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
            if (sparkleTick) {
                // Bright green sparkles spiraling upward.
                double phase = storyTicks * 0.12;
                for (int i = 0; i < 5; i++) {
                    double angle = phase + i * (Math.PI * 2.0 / 5.0);
                    double radius = 1.15 + 0.25 * Math.sin(phase * 0.5 + i);
                    storyCameraWorld.spawnParticles(viewer, ParticleTypes.HAPPY_VILLAGER, true,
                            cx + Math.cos(angle) * radius,
                            cy + 0.15 + i * 0.22 + 0.15 * Math.sin(phase + i),
                            cz + Math.sin(angle) * radius, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
            if (waveTick) {
                // Expanding shockwave ring of green dust along the ground.
                for (int i = 0; i < 18; i++) {
                    double angle = i * (Math.PI * 2.0 / 18.0) + storyTicks * 0.03;
                    storyCameraWorld.spawnParticles(viewer, AURA_DUST_LIME, true,
                            cx + Math.cos(angle) * 1.7, cy - 0.42, cz + Math.sin(angle) * 1.7,
                            1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }

    private static double smoothstep(double value) {
        return value * value * (3.0 - 2.0 * value);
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
     * Build a visible magmatic raft whose top sits at the water surface and
     * return the position directly above it, so the landed camera rests on the
     * surface instead of sinking into the water.
     */
    private BlockPos createWaterImpactSurface(ServerWorld world, BlockPos center) {
        int waterTopY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,
                center.getX(), center.getZ()) - 1;
        if (!isWaterAt(world, center.getX(), waterTopY, center.getZ())) {
            // The heightmap may point at a plant or boat above the water; find
            // the actual top water block in the centre column instead.
            for (int y = waterTopY + 3; y >= waterTopY - 6; y--) {
                if (isWaterAt(world, center.getX(), y, center.getZ())) {
                    waterTopY = y;
                    break;
                }
            }
        }
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > 36) continue;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int surfaceY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                if (Math.abs(surfaceY - waterTopY) > 1 || !isWaterAt(world, x, surfaceY, z)) {
                    surfaceY = waterTopY;
                }
                if (isWaterAt(world, x, surfaceY, z)) {
                    BlockState raft = distanceSquared <= 16 ? Blocks.MAGMA_BLOCK.getDefaultState()
                            : Blocks.OBSIDIAN.getDefaultState();
                    world.setBlockState(new BlockPos(x, surfaceY, z), raft, Block.NOTIFY_ALL);
                } else {
                    // Shore column inside the outer ring: keep the landing cell
                    // clear so the camera cannot be buried by terrain or plants.
                    for (int clearY = waterTopY + 1; clearY <= waterTopY + 3; clearY++) {
                        BlockPos above = new BlockPos(x, clearY, z);
                        BlockState state = world.getBlockState(above);
                        if (!state.isAir() && state.getFluidState().isEmpty()
                                && !state.hasBlockEntity() && !state.isOf(Blocks.BEDROCK)) {
                            world.setBlockState(above, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                        }
                    }
                }
            }
        }
        // The raft replaces the top water block, so its top face is at waterTopY + 1.
        return new BlockPos(center.getX(), waterTopY + 1, center.getZ());
    }

    private static boolean isWaterAt(ServerWorld world, int x, int y, int z) {
        if (y < world.getBottomY() || y >= world.getTopY()) return false;
        return world.getBlockState(new BlockPos(x, y, z)).getFluidState().isIn(FluidTags.WATER);
    }

    /** Remove the impact column and carve a shallow bowl that follows the actual ground. */
    private BlockPos createImpactCrater(ServerWorld world, BlockPos center, boolean waterImpact) {
        int extent = CraterGeometry.DEBRIS_RADIUS + 1;
        int width = extent * 2 + 1;
        int[][] groundY = new int[width][width];
        long seed = world.getSeed() ^ center.asLong();

        // Use terrain height, deliberately excluding leaves. The old WORLD_SURFACE
        // sampling treated tree crowns and rooftops as ground and built floating debris.
        for (int dx = -extent; dx <= extent; dx++) {
            for (int dz = -extent; dz <= extent; dz++) {
                int x = center.getX() + dx, z = center.getZ() + dz;
                groundY[dx + extent][dz + extent] = findTerrainSurface(world, x, z);
            }
        }

        int centerGround = groundY[extent][extent];
        int centerFloor = centerGround - CraterGeometry.bowlDepth(0, 0, seed);
        if (waterImpact) sealCraterPerimeter(world, center, groundY, extent, centerFloor);

        // Clear every object above the real soil/stone surface in the impact radius.
        // Scanning for terrain blocks (instead of relying on a heightmap) is essential:
        // trunks are motion-blocking too, and used to be mistaken for the ground.
        for (int dx = -CraterGeometry.RIM_RADIUS; dx <= CraterGeometry.RIM_RADIUS; dx++) {
            for (int dz = -CraterGeometry.RIM_RADIUS; dz <= CraterGeometry.RIM_RADIUS; dz++) {
                if (dx * dx + dz * dz > CraterGeometry.RIM_RADIUS * CraterGeometry.RIM_RADIUS) continue;
                int ix = dx + extent, iz = dz + extent;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int terrainY = groundY[ix][iz];
                int topY = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z) - 1;
                for (int y = terrainY + 1; y <= topY; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir() || state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)) continue;
                    world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }

                int depth = CraterGeometry.bowlDepth(dx, dz, seed);
                // Excavate down into the native soil/stone, then replace only the
                // supported exposed floor with hellstone. No material is placed above
                // the old land surface, so trees/buildings cannot turn into floating piles.
                for (int layer = 0; layer < depth; layer++) {
                    BlockPos pos = new BlockPos(x, terrainY - layer, z);
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir() || state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.BARRIER)) break;
                    world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                }
                int exposedFloorY = terrainY - depth;
                BlockPos floor = new BlockPos(x, exposedFloorY, z);
                BlockState support = world.getBlockState(floor);
                if (!support.isAir() && !support.isOf(Blocks.BEDROCK) && !support.isOf(Blocks.BARRIER)) {
                    world.setBlockState(floor, craterMaterial(dx, dz, depth, seed), Block.NOTIFY_ALL);
                }
            }
        }

        // Rebuild the impact lip after excavation: a low continuous irregular rim,
        // two-block ridges in select sectors, and sparse ejecta outside the ring.
        // These are the terraced silhouettes described by CraterGeometry rather than
        // a perfectly circular empty hole. Block entities remain untouched.
        for (int dx = -extent; dx <= extent; dx++) {
            for (int dz = -extent; dz <= extent; dz++) {
                int ix = dx + extent, iz = dz + extent;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int terrainY = groundY[ix][iz];
                int rimHeight = CraterGeometry.rimHeight(dx, dz, seed);
                for (int layer = 0; layer < rimHeight; layer++) {
                    BlockPos rimPos = new BlockPos(x, terrainY + 1 + layer, z);
                    if (!world.isInBuildLimit(rimPos)) continue;
                    BlockState existing = world.getBlockState(rimPos);
                    if (existing.hasBlockEntity() || (!existing.isAir() && !existing.isReplaceable())) continue;
                    world.setBlockState(rimPos, craterMaterial(dx, dz, 10 + layer, seed), Block.NOTIFY_ALL);
                }
                if (rimHeight == 0 && CraterGeometry.debrisHeight(dx, dz, seed) > 0) {
                    BlockPos debris = new BlockPos(x, terrainY + 1, z);
                    if (world.isInBuildLimit(debris)) {
                        BlockState existing = world.getBlockState(debris);
                        if (!existing.hasBlockEntity() && (existing.isAir() || existing.isReplaceable())) {
                            world.setBlockState(debris, craterMaterial(dx, dz, 20, seed), Block.NOTIFY_ALL);
                        }
                    }
                }
            }
        }

        // Remove water within the carved bowl so it cannot refill immediately.
        for (int dx = -CraterGeometry.BOWL_RADIUS; dx <= CraterGeometry.BOWL_RADIUS; dx++) {
            for (int dz = -CraterGeometry.BOWL_RADIUS; dz <= CraterGeometry.BOWL_RADIUS; dz++) {
                if (dx * dx + dz * dz > CraterGeometry.BOWL_RADIUS * CraterGeometry.BOWL_RADIUS) continue;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int top = world.getTopY(Heightmap.Type.WORLD_SURFACE, x, z);
                int floor = groundY[dx + extent][dz + extent]
                        - CraterGeometry.bowlDepth(dx, dz, seed);
                for (int y = Math.max(world.getBottomY(), floor); y <= top; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.getBlockState(pos).getFluidState().isEmpty()) {
                        world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
                    }
                }
            }
        }
        return new BlockPos(center.getX(), centerFloor + 1, center.getZ());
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
        // Keep synchronous terrain sampling bounded: the old 1024-attempt loop
        // could load/generate hundreds of distant chunks during a single server tick.
        // Sampling 96 independent annulus points is ample while capping worldgen work.
        for (int attempt = 0; attempt < 96 && landing == null; attempt++) {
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
            if (ground.isAir() || (!ground.getFluidState().isEmpty() && !inWater)
                    || ground.hasBlockEntity() || ground.isOf(Blocks.BEDROCK) || ground.isOf(Blocks.BARRIER)) continue;
            if (!world.getBlockState(candidate.up()).getFluidState().isEmpty()
                    || !world.getBlockState(candidate.up(2)).getFluidState().isEmpty()) continue;
            boolean clearOfPlayers = true;
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                if (player.getServerWorld() == world && player.squaredDistanceTo(x + 0.5, y + 0.5, z + 0.5)
                        < 500.0 * 500.0) {
                    clearOfPlayers = false;
                    break;
                }
            }
            boolean safeFootprint = inWater ? isWaterImpactFootprint(world, x, z)
                    : isCraterFootprintDry(world, x, z);
            if (clearOfPlayers && safeFootprint) {
                landing = candidate;
                waterLanding = inWater;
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
        // Fixed high launch plus a controlled ~80-second flight gives players
        // time to notice the warning and follow the distant smoke trail.
        double spawnHeight = groundY + 220.0;
        flightStart = new Vec3d(x, spawnHeight, z);
        flightTarget = new Vec3d(landing.getX() + 0.5, groundY, landing.getZ() + 0.5);
        flightTicks = 0;
        fallingCamera = new ItemEntity(world, x, spawnHeight, z, stack);
        fallingCamera.setCustomNameVisible(true);
        fallingCamera.setPickupDelayInfinite();
        fallingCamera.setNeverDespawn();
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
        campaign.cameraGranted = true;
        campaign.storyStarted = false;
        campaign.startedThisRun = false;
        campaign.storyCameraPos = null;
        campaign.storyCameraWorld = null;
        collector.getServerWorld().setBlockState(cameraPos, Blocks.AIR.getDefaultState(), Block.NOTIFY_ALL);
        campaign.save();
        for (ServerPlayerEntity player : campaign.server.getPlayerManager().getPlayerList()) {
            campaign.grantTo(player);
            // Shared pickup presentation: each client displays the camera model in
            // the same centered floating-item animation, not the vanilla totem sprite.
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,
                    ru.polaroid.story.network.PolaroidPackets.s2c("story_camera_pickup", new NbtCompound()));
            player.sendMessage(Text.literal(player == collector
                            ? "Ты поднял камеру. История начинается…"
                            : collector.getGameProfile().getName() + " поднял камеру. История начинается…")
                    .formatted(Formatting.GOLD), true);
        }
        collector.getServerWorld().playSound(null, collector.getX(), collector.getY(), collector.getZ(),
                SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 1.5f, 1.2f);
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
