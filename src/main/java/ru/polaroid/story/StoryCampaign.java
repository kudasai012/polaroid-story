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
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;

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
    private static final ChunkTicketType<ChunkPos> METEOR_TICKET = ChunkTicketType.create(
            "polaroid_story_meteor", Comparator.comparingLong(ChunkPos::toLong));
    private static StoryCampaign active;

    private final MinecraftServer server;
    private final Path stateFile;
    private boolean cameraGranted;
    private boolean storyStarted;
    private boolean startedThisRun;
    private int countdownTicks;
    private ItemEntity fallingCamera;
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
            // Stop at the first collidable block along the flight segment. This makes
            // the impact point the tree/building hit rather than allowing the visual
            // prop to tunnel through it on its way to the planned landing.
            Vec3d from = fallingCamera.getPos();
            Vec3d to = from.add(fallingVelocityX, fallingVelocityY, fallingVelocityZ);
            // Move a temporary server ticket along the meteor's path so its chunk
            // stays ticking even when no player is nearby. Radius 31 keeps the
            // central chunk active; the ticket is released as the meteor advances.
            updateMeteorTicket(serverWorld, BlockPos.ofFloored(to.x, to.y, to.z));
            BlockHitResult obstruction = serverWorld.raycast(new RaycastContext(from, to,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, fallingCamera));
            if (obstruction.getType() == HitResult.Type.BLOCK) {
                PolaroidStoryMod.LOGGER.info("Story meteor collided with {} at {}",
                        serverWorld.getBlockState(obstruction.getBlockPos()).getBlock(), obstruction.getBlockPos());
                Vec3d hit = obstruction.getPos();
                fallingCamera.setPosition(hit.x, hit.y, hit.z);
                fallingCamera.setVelocity(0.0, 0.0, 0.0);
                fallingCamera.setOnGround(true);
                forcedBlockImpact = true;
            } else {
                // Drive the artifact on a long, cinematic diagonal arc toward the reserved dry landing.
                fallingCamera.setVelocity(fallingVelocityX, fallingVelocityY, fallingVelocityZ);
            }
            Vec3d trail = fallingCamera.getPos();
            // Send the comet directly to every player in this dimension with force=true.
            // The default broadcast is range-limited and can hide effects at this distance.
            // Every other tick gives a dense, overlapping trail without per-tick packet spam.
            if (storyTicks % 2 == 0) {
                for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
                    if (viewer.getServerWorld() != serverWorld) continue;
                    // Neutral smoke-only trail: avoid blue sky/fire/portal particles
                    // that make the effect look tinted to observers at range.
                    serverWorld.spawnParticles(viewer, ParticleTypes.SMOKE, true,
                            trail.x, trail.y, trail.z, 34, 0.42, 0.42, 0.42, 0.012);
                    serverWorld.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                            trail.x, trail.y - 0.45, trail.z, 70, 1.35, 1.15, 1.35, 0.018);
                    serverWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_COSY_SMOKE, true,
                            trail.x, trail.y - 0.25, trail.z, 46, 1.05, 1.0, 1.05, 0.012);
                    serverWorld.spawnParticles(viewer, ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, true,
                            trail.x, trail.y - 0.55, trail.z, 20, 0.75, 1.1, 0.75, 0.008);
                    if (storyTicks % 6 == 0) {
                        // A broad gray plume rises above the descending artifact,
                        // rather than ending as a small puff below its position.
                        for (int height = 8; height <= 56; height += 8) {
                            serverWorld.spawnParticles(viewer, ParticleTypes.LARGE_SMOKE, true,
                                    trail.x, trail.y + height, trail.z, 3,
                                    0.75, 1.2, 0.75, 0.018);
                        }
                    }
                    if (storyTicks % 10 == 0) {
                        serverWorld.spawnParticles(viewer, ParticleTypes.FLASH, true,
                                trail.x, trail.y + 0.15, trail.z, 1, 0.0, 0.0, 0.0, 0.0);
                    }
                }
            }
        }
        boolean reachesWaterSurface = fallingCamera != null && !fallingCamera.isRemoved()
                && plannedWaterLanding && plannedLanding != null
                && fallingCamera.getY() <= plannedLanding.getY() + 1.25
                && Math.pow(fallingCamera.getX() - plannedLanding.getX() - 0.5, 2)
                + Math.pow(fallingCamera.getZ() - plannedLanding.getZ() - 0.5, 2) < 9.0;
        boolean waterImpact = fallingCamera != null && !fallingCamera.isRemoved()
                && (fallingCamera.isTouchingWater() || reachesWaterSurface);
        if (fallingCamera != null && !fallingCamera.isRemoved()
                && (fallingCamera.isOnGround() || waterImpact || forcedBlockImpact) && !impactPlayed) {
            impactPlayed = true;
            World world = fallingCamera.getWorld();
            BlockPos cameraBlockPos = fallingCamera.getBlockPos();
            if (world instanceof ServerWorld serverWorld) {
                cameraBlockPos = waterImpact
                        ? createWaterImpactSurface(serverWorld, cameraBlockPos)
                        : createImpactCrater(serverWorld, cameraBlockPos, false);
                serverWorld.setBlockState(cameraBlockPos, ModBlocks.STORY_CAMERA.getDefaultState(), Block.NOTIFY_ALL);
                storyCameraPos = cameraBlockPos.toImmutable();
                storyCameraWorld = serverWorld;
                save();
                fallingCamera.discard();
            }
            releaseMeteorTicket();
            world.playSound(null, fallingCamera.getBlockPos(), SoundEvents.BLOCK_ANVIL_LAND,
                    SoundCategory.BLOCKS, 0.75f, 1.35f);
            if (world instanceof ServerWorld serverWorld) {
                Vec3d impact = fallingCamera.getPos();
                serverWorld.spawnParticles(ParticleTypes.CLOUD, impact.x, impact.y + 0.15, impact.z,
                        12, 0.28, 0.10, 0.28, 0.06);
                serverWorld.spawnParticles(ParticleTypes.CRIT, impact.x, impact.y + 0.2, impact.z,
                        8, 0.16, 0.16, 0.16, 0.04);
            }
            arrivedPlayers.clear();
        }
        tickStoryCameraAura();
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
        if (!storyCameraWorld.isChunkLoaded(storyCameraPos)) return;
        if (!storyCameraWorld.getBlockState(storyCameraPos).isOf(ModBlocks.STORY_CAMERA)) {
            storyCameraPos = null;
            storyCameraWorld = null;
            save();
            return;
        }
        if (storyTicks % 4 == 0) {
            double phase = storyTicks * 0.10;
            for (ServerPlayerEntity viewer : server.getPlayerManager().getPlayerList()) {
                if (viewer.getServerWorld() != storyCameraWorld
                        || viewer.squaredDistanceTo(storyCameraPos.getX() + 0.5,
                        storyCameraPos.getY() + 0.5, storyCameraPos.getZ() + 0.5) > 64.0 * 64.0) continue;
                for (int i = 0; i < 8; i++) {
                    double angle = phase + i * (Math.PI / 4.0);
                    double radius = 0.85 + 0.12 * Math.sin(phase + i);
                    storyCameraWorld.spawnParticles(viewer, ParticleTypes.HAPPY_VILLAGER, true,
                            storyCameraPos.getX() + 0.5 + Math.cos(angle) * radius,
                            storyCameraPos.getY() + 0.25 + (i % 3) * 0.3,
                            storyCameraPos.getZ() + 0.5 + Math.sin(angle) * radius,
                            1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }

    private void broadcastCountdown(String line) {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            player.sendMessage(Text.literal(line).formatted(Formatting.GOLD), true);
        }
    }

    /** Build a visible magmatic raft at the waterline and place the camera just above it. */
    private BlockPos createWaterImpactSurface(ServerWorld world, BlockPos center) {
        int centerSurfaceY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,
                center.getX(), center.getZ());
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > 36) continue;
                int x = center.getX() + dx, z = center.getZ() + dz;
                int surfaceY = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                BlockPos waterPos = new BlockPos(x, surfaceY, z);
                if (!world.getBlockState(waterPos).getFluidState().isIn(FluidTags.WATER)) continue;
                BlockState raft = distanceSquared <= 16 ? Blocks.MAGMA_BLOCK.getDefaultState()
                        : Blocks.OBSIDIAN.getDefaultState();
                world.setBlockState(waterPos, raft, Block.NOTIFY_ALL);
            }
        }
        return new BlockPos(center.getX(), centerSurfaceY, center.getZ());
    }

    /** Remove the impact column and carve a shallow bowl that follows the actual ground. */
    private BlockPos createImpactCrater(ServerWorld world, BlockPos center, boolean waterImpact) {
        int extent = CraterGeometry.RIM_RADIUS + 2;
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
                    world.setBlockState(floor, craterMaterial(dx, dz, depth, seed,
                            Blocks.NETHERRACK.getDefaultState()), Block.NOTIFY_ALL);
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
                    world.setBlockState(rimPos, craterMaterial(dx, dz, layer + 2, seed,
                            Blocks.BLACKSTONE.getDefaultState()), Block.NOTIFY_ALL);
                }
                if (rimHeight == 0 && CraterGeometry.debrisHeight(dx, dz, seed) > 0) {
                    BlockPos debris = new BlockPos(x, terrainY + 1, z);
                    if (world.isInBuildLimit(debris)) {
                        BlockState existing = world.getBlockState(debris);
                        if (!existing.hasBlockEntity() && (existing.isAir() || existing.isReplaceable())) {
                            world.setBlockState(debris, craterMaterial(dx, dz, 4, seed,
                                    Blocks.BLACKSTONE.getDefaultState()), Block.NOTIFY_ALL);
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

    private BlockState craterMaterial(int dx, int dz, int layer, long seed, BlockState fallback) {
        int hash = Math.floorMod((int) (seed ^ dx * 341873128712L ^ dz * 132897987541L ^ layer * 0x9E3779B9L), 16);
        if (hash == 0) return Blocks.OBSIDIAN.getDefaultState();
        if (hash < 4) return Blocks.NETHERRACK.getDefaultState();
        if (hash < 7) return Blocks.BLACKSTONE.getDefaultState();
        if (hash < 9) return Blocks.BASALT.getDefaultState();
        if (hash == 9) return Blocks.MAGMA_BLOCK.getDefaultState();
        if (hash < 12) return Blocks.CRYING_OBSIDIAN.getDefaultState();
        if (hash < 14) return Blocks.POLISHED_BLACKSTONE_BRICKS.getDefaultState();
        if (hash == 14) return Blocks.RED_NETHER_BRICKS.getDefaultState();
        return Blocks.NETHERRACK.getDefaultState();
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
            double radius = 500.0 + world.random.nextDouble() * 300.0;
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
        double flightTicks = 1600.0;
        fallingCamera = new ItemEntity(world, x, spawnHeight, z, stack);
        fallingCamera.setCustomNameVisible(true);
        fallingCamera.setPickupDelayInfinite();
        fallingCamera.setNeverDespawn();
        fallingVelocityX = dx / flightTicks;
        fallingVelocityY = (groundY - spawnHeight) / flightTicks;
        fallingVelocityZ = dz / flightTicks;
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
