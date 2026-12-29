package ru.polaroid.story.album;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.SleepCutsceneManager;
import ru.polaroid.story.network.PolaroidPackets;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AlbumServer {
    public static final int CHUNK_SIZE = PreviewFrame.CHUNK_SIZE;
    public static final int MAX_IMAGE_BYTES = PhotoPng.MAX_FILE_BYTES;
    /** Metadata pages keep a growing world archive below the payload limit. */
    public static final int ALBUM_SYNC_PAGE_SIZE = 8;
    public static final int MAX_PARTICIPANTS = 8;
    public static final double GROUP_RADIUS = 8.0;
    public static final long CAPTURE_COOLDOWN_MS = 40_000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type PHOTO_LIST_TYPE = new TypeToken<List<PhotoMetadata>>() {}.getType();
    private static AlbumServer current;

    /** Inclusive radius boundary shared by the authoritative server and client camera framing. */
    public static boolean isWithinGroupRadius(double squaredDistance) {
        return squaredDistance <= GROUP_RADIUS * GROUP_RADIUS;
    }

    /** A capture is rejected before this elapsed time; exactly the cooldown is allowed. */
    public static boolean isCooldownActive(long now, Long lastCaptureAt) {
        return lastCaptureAt != null && now - lastCaptureAt < CAPTURE_COOLDOWN_MS;
    }

    /** Preview relay uses the time of the previous complete relay, not reassembly start. */
    public static boolean isPreviewRelayRateLimited(long now, Long lastRelayAt) {
        return lastRelayAt != null && now - lastRelayAt < PreviewFrame.MIN_INTERVAL_MS;
    }

    /** Capacity before adding another member; the photographer already occupies slot one. */
    public static boolean hasParticipantCapacity(int currentGroupSize) {
        return currentGroupSize >= 1 && currentGroupSize < MAX_PARTICIPANTS;
    }

    private final MinecraftServer server;
    private final Path root;
    private final Path photosDir;
    private final Path metadataFile;
    private final Path portfolioStateFile;
    private final Path tasksStateFile;
    private boolean portfolioUnlocked;
    private boolean sleepTaskUnlocked;
    private boolean sleepCompleted;
    private final List<PhotoMetadata> photos = new ArrayList<>();
    private final Map<UUID, PendingCapture> pending = new HashMap<>();
    private final Map<UUID, PendingPreview> pendingPreviews = new HashMap<>();
    private final Map<UUID, Long> previewSequences = new HashMap<>();
    private final Map<UUID, Long> previewLastRelayAt = new HashMap<>();
    private final Map<UUID, Integer> poses = new HashMap<>();
    private final Set<UUID> viewfinders = new HashSet<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Set<UUID> firstPhotoAwarded = new HashSet<>();
    private long lastCaptureTimestamp;

    private AlbumServer(MinecraftServer server) {
        this.server = server;
        this.root = server.getSavePath(WorldSavePath.ROOT).resolve("polaroid_story");
        this.photosDir = root.resolve("photos");
        this.metadataFile = root.resolve("album.json");
        this.portfolioStateFile = root.resolve("portfolio-state.json");
        this.tasksStateFile = root.resolve("tasks-state.json");
        load();
        loadPortfolioState();
        loadTasksState();
    }

    public static void registerEvents() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            current = new AlbumServer(server);
            PolaroidStoryMod.LOGGER.info("Polaroid album loaded from {}", current.root);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (current != null && current.server == server) {
                SleepCutsceneManager.reset();
                current = null;
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayerEntity player = handler.player;
            if (current != null) {
                current.sync(player);
                current.evaluateFirstPhotoAdvancements(null);
            }
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (current != null) current.removePlayer(handler.player.getUuid());
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (current != null && current.server == server) current.tick();
            SleepCutsceneManager.tick(server);
        });
    }

    public static boolean isSleepTaskUnlocked() {
        return current != null && current.sleepTaskUnlocked;
    }

    public static boolean isSleepCompleted() {
        return current != null && current.sleepCompleted;
    }

    public static int commandUnlockSleepTask(ServerPlayerEntity player) {
        AlbumServer album = current;
        if (album == null) return 0;
        album.unlockSleepTaskForTest();
        if (player != null) {
            player.giveItemStack(new ItemStack(net.minecraft.item.Items.RED_BED, 2));
        }
        return 1;
    }

    private void unlockSleepTaskForTest() {
        sleepTaskUnlocked = true;
        sleepCompleted = false;
        saveTasksState();
        broadcastSleepState();
    }

    private void unlockSleepTaskIfNeeded() {
        if (sleepTaskUnlocked) return;
        sleepTaskUnlocked = true;
        saveTasksState();
        broadcastSleepState();
    }

    private void markSleepCompleted() {
        if (sleepCompleted) return;
        sleepCompleted = true;
        saveTasksState();
        broadcastSleepState();
    }

    private void broadcastSleepState() {
        for (ServerPlayerEntity online : server.getPlayerManager().getPlayerList()) {
            sendSleepState(online);
        }
    }

    private void sendSleepState(ServerPlayerEntity player) {
        NbtCompound data = new NbtCompound();
        data.putBoolean("unlocked", sleepTaskUnlocked);
        data.putBoolean("completed", sleepCompleted);
        send(player, "sleep_state", data);
    }

    private void grantSleepAdvancement(ServerPlayerEntity player) {
        var advancement = server.getAdvancementLoader().get(Identifier.of("polaroid_story", "story/sweet_dreams"));
        if (advancement != null) player.getAdvancementTracker().grantCriterion(advancement, "sleep_together");
    }

    public static int commandSetPortfolioUnlocked(boolean unlocked) {
        AlbumServer album = current;
        if (album == null) return 0;
        album.setPortfolioUnlocked(unlocked);
        return 1;
    }

    private void setPortfolioUnlocked(boolean unlocked) {
        portfolioUnlocked = unlocked;
        try {
            Files.createDirectories(root);
            Files.writeString(portfolioStateFile, GSON.toJson(Map.of("unlocked", unlocked)));
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.error("Could not save portfolio lock state", exception);
        }
        for (ServerPlayerEntity online : server.getPlayerManager().getPlayerList()) {
            sendPortfolioState(online);
            if (unlocked) grantPortfolioAdvancement(online);
        }
    }

    private void sendPortfolioState(ServerPlayerEntity player) {
        NbtCompound data = new NbtCompound();
        data.putBoolean("unlocked", portfolioUnlocked);
        send(player, "portfolio_state", data);
    }

    private void grantPortfolioAdvancement(ServerPlayerEntity player) {
        var advancement = server.getAdvancementLoader().get(Identifier.of("polaroid_story", "story/portfolio_unlocked"));
        if (advancement != null) player.getAdvancementTracker().grantCriterion(advancement, "unlock");
    }

    public static void handlePacket(PolaroidPackets.C2S packet, ServerPlayerEntity player) {
        AlbumServer album = current;
        if (album == null) return;
        try {
            album.handle(packet, player);
        } catch (RuntimeException exception) {
            PolaroidStoryMod.LOGGER.warn("Rejected malformed Polaroid packet '{}': {}", packet.action(), exception.toString());
            NbtCompound data = new NbtCompound();
            if (packet.data().containsUuid("id")) data.putUuid("id", packet.data().getUuid("id"));
            data.putString("reason", "Некорректный запрос съёмки. Попробуйте ещё раз.");
            send(player, "reject", data);
        }
    }

    private void handle(PolaroidPackets.C2S packet, ServerPlayerEntity player) {
        switch (packet.action()) {
            case "view" -> setViewfinder(packet.data(), player);
            case "capture" -> beginCapture(packet.data(), player);
            case "cancel" -> cancelCapture(packet.data(), player);
            case "chunk" -> receiveChunk(packet.data(), player);
            case "preview" -> receivePreview(packet.data(), player);
            case "sync" -> sync(player);
            case "request_image" -> sendImage(packet.data(), player);
            case "edit_portfolio" -> editPortfolio(packet.data(), player);
            case "sleep_hand_pose" -> ru.polaroid.story.SleepCutsceneManager.handleHandPose(packet.data(), player);
            default -> PolaroidStoryMod.LOGGER.warn("Unknown Polaroid action: {}", packet.action());
        }
    }

    private void setViewfinder(NbtCompound data, ServerPlayerEntity player) {
        boolean active = data.getBoolean("active");
        UUID uuid = player.getUuid();
        if (!active) {
            closeViewfinder(player, false);
            return;
        }
        Hand hand = cameraHand(player);
        if (hand == null) {
            reject(player, null, "Возьмите фотоаппарат в основную или дополнительную руку.");
            return;
        }
        viewfinders.add(uuid);
        poses.put(uuid, -1);
        pendingPreviews.remove(uuid);
        previewSequences.remove(uuid);
        previewLastRelayAt.remove(uuid);
        if (!player.isUsingItem()) player.setCurrentHand(hand);
        broadcastPose(uuid, true);
        broadcastPreviewState(uuid, true);
    }

    private void cancelCapture(NbtCompound data, ServerPlayerEntity player) {
        if (!data.containsUuid("id")) return;
        UUID id = data.getUuid("id");
        PendingCapture capture = pending.get(id);
        if (capture != null && capture.photographer.equals(player.getUuid())) {
            pending.remove(id);
            evaluateFirstPhotoAdvancements(null);
        }
    }

    private void closeViewfinder(ServerPlayerEntity player, boolean silent) {
        UUID uuid = player.getUuid();
        boolean wasActive = viewfinders.remove(uuid);
        poses.remove(uuid);
        pendingPreviews.remove(uuid);
        previewSequences.remove(uuid);
        previewLastRelayAt.remove(uuid);
        if (player.getActiveItem().isOf(ModItems.CAMERA)) player.stopUsingItem();
        if (!silent) {
            broadcastPose(uuid, false);
            if (wasActive) broadcastPreviewState(uuid, false);
        }
    }

    private void beginCapture(NbtCompound data, ServerPlayerEntity player) {
        UUID id = data.getUuid("id");
        long now = Math.max(System.currentTimeMillis(), lastCaptureTimestamp + 1L);
        lastCaptureTimestamp = now;
        boolean sleepCutscene = data.getBoolean("sleepCutscene");
        if (sleepCutscene) {
            beginSleepCapture(id, now, player);
            return;
        }
        Long cooldown = cooldowns.get(player.getUuid());
        if (isCooldownActive(now, cooldown)) {
            reject(player, id, "Подождите немного перед следующей фотографией.");
            return;
        }
        Hand hand = cameraHand(player);
        if (hand == null) {
            reject(player, id, "Возьмите фотоаппарат в основную или дополнительную руку.");
            return;
        }
        if (!viewfinders.contains(player.getUuid())) {
            reject(player, id, "Сначала откройте селфи-видоискатель правой кнопкой мыши.");
            return;
        }
        for (PendingCapture capture : pending.values()) {
            if (capture.photographer.equals(player.getUuid())) {
                reject(player, id, "Эта съёмка ещё не завершена.");
                return;
            }
        }
        if (findPhoto(id) != null || pending.containsKey(id)) {
            reject(player, id, "Идентификатор фотографии уже используется.");
            return;
        }

        PhotoFrame.Camera frame;
        try {
            frame = new PhotoFrame.Camera(data.getDouble("cameraX"), data.getDouble("cameraY"),
                    data.getDouble("cameraZ"), data.getDouble("cameraYaw"), data.getDouble("cameraPitch"),
                    data.getDouble("fov"), data.getDouble("aspect"));
        } catch (IllegalArgumentException exception) {
            reject(player, id, "Некорректная позиция объектива. Обновите мод на клиенте и сервере.");
            return;
        }
        Vec3d cameraPos = new Vec3d(frame.x(), frame.y(), frame.z());
        if (!validCameraBoom(player, cameraPos)) {
            reject(player, id, "Объектив слишком далеко или за стеной. Встаньте на открытом месте.");
            return;
        }

        List<ServerPlayerEntity> group = new ArrayList<>();
        group.add(player); // Solo is a valid ordinary selfie, not an error.
        for (ServerPlayerEntity other : server.getPlayerManager().getPlayerList()) {
            if (other == player || other.getWorld() != player.getWorld()) continue;
            if (!hasParticipantCapacity(group.size())) break;
            if (other.isSpectator() || other.isInvisible()) continue;
            if (!isWithinGroupRadius(player.getPos().squaredDistanceTo(other.getPos()))) continue;
            if (!isInPhotoFrame(frame, cameraPos, player, other)) continue;
            group.add(other);
        }

        boolean portfolio = data.getBoolean("portfolio");
        if (portfolio) {
            if (!portfolioUnlocked) {
                reject(player, id, "Портфолио пока заблокировано.");
                return;
            }
            group.clear();
            group.add(player); // Portfolio prints are private to their photographer.
        } else if (group.size() < 2) {
            reject(player, id, "Сюжетный снимок можно сделать только с другом рядом и в кадре.");
            return;
        }

        List<PhotoMetadata.Participant> participants = new ArrayList<>();
        for (ServerPlayerEntity member : group) {
            participants.add(new PhotoMetadata.Participant(member.getUuid(), member.getNameForScoreboard()));
        }
        boolean shared = !portfolio && group.size() > 1;
        PhotoMetadata metadata = new PhotoMetadata(id,
                portfolio ? "Без названия" : AchievementCatalog.FRIENDS_TITLE,
                portfolio ? AchievementCatalog.PORTFOLIO_PAGE : AchievementCatalog.FRIENDS_PAGE,
                player.getUuid(), player.getNameForScoreboard(), participants, now,
                player.getWorld().getRegistryKey().getValue().toString(),
                player.getX(), player.getY(), player.getZ(), 512, 384);
        pending.put(id, new PendingCapture(metadata, player.getUuid()));
        cooldowns.put(player.getUuid(), now);
        poses.put(player.getUuid(), viewfinders.contains(player.getUuid()) ? -1 : 40);
        if (!player.isUsingItem()) player.setCurrentHand(hand);
        player.swingHand(hand);
        broadcastPose(player.getUuid(), true);

        NbtCompound accepted = new NbtCompound();
        accepted.putUuid("id", id);
        send(player, "accepted", accepted);
    }

    private void beginSleepCapture(UUID id, long now, ServerPlayerEntity player) {
        if (!SleepCutsceneManager.canPhotographerCapture(player)) {
            reject(player, id, "Сейчас нельзя сделать снимок этой сцены.");
            return;
        }
        // Clear any stale pending upload from the same photographer so retries/auto-shutter never deadlock.
        pending.entrySet().removeIf(entry -> entry.getValue().photographer.equals(player.getUuid())
                && now - entry.getValue().metadata.timestamp > 8_000L);
        for (PendingCapture capture : pending.values()) {
            if (capture.photographer.equals(player.getUuid())) {
                reject(player, id, "Эта съёмка ещё не завершена.");
                return;
            }
        }
        if (findPhoto(id) != null || pending.containsKey(id)) {
            reject(player, id, "Идентификатор фотографии уже используется.");
            return;
        }
        List<ServerPlayerEntity> group = SleepCutsceneManager.getActiveParticipants(server, player);
        if (group.size() < 2) {
            reject(player, id, "Для этого снимка нужны оба игрока рядом.");
            return;
        }
        List<PhotoMetadata.Participant> participants = new ArrayList<>();
        for (ServerPlayerEntity member : group) {
            participants.add(new PhotoMetadata.Participant(member.getUuid(), member.getNameForScoreboard()));
        }
        PhotoMetadata metadata = new PhotoMetadata(id,
                AchievementCatalog.SLEEP_TITLE,
                AchievementCatalog.SLEEP_PAGE,
                player.getUuid(), player.getNameForScoreboard(), participants, now,
                player.getWorld().getRegistryKey().getValue().toString(),
                player.getX(), player.getY(), player.getZ(), 512, 384);
        pending.put(id, new PendingCapture(metadata, player.getUuid()));
        NbtCompound accepted = new NbtCompound();
        accepted.putUuid("id", id);
        send(player, "accepted", accepted);
    }

    private static boolean validCameraBoom(ServerPlayerEntity photographer, Vec3d cameraPos) {
        Vec3d eye = photographer.getEyePos();
        double distance = eye.distanceTo(cameraPos);
        if (!Double.isFinite(distance) || distance < 0.20 || distance > 6.0) return false;
        BlockHitResult hit = photographer.getWorld().raycast(new RaycastContext(eye, cameraPos,
                RaycastContext.ShapeType.VISUAL, RaycastContext.FluidHandling.NONE, photographer));
        return hit.getType() == HitResult.Type.MISS;
    }

    /** Requires an unoccluded head/torso sample inside the exact dashed crop. */
    private static boolean isInPhotoFrame(PhotoFrame.Camera frame, Vec3d cameraPos,
                                          ServerPlayerEntity photographer, ServerPlayerEntity other) {
        PhotoFrame.Point feet = new PhotoFrame.Point(other.getX(), other.getY(), other.getZ());
        for (PhotoFrame.Point sample : PhotoFrame.upperBodySamples(feet, other.getWidth(), other.getHeight())) {
            if (!PhotoFrame.insideCrop(frame, sample)) continue;
            Vec3d target = new Vec3d(sample.x(), sample.y(), sample.z());
            BlockHitResult hit = photographer.getWorld().raycast(new RaycastContext(cameraPos, target,
                    RaycastContext.ShapeType.VISUAL, RaycastContext.FluidHandling.NONE, photographer));
            if (hit.getType() == HitResult.Type.MISS) return true;
        }
        return false;
    }

    /**
     * Reassembles one fixed-size raw frame before relaying it.  A client can
     * have only one partial preview and one sequence in flight; new sequences
     * are rate limited independently of the final-photo cooldown.
     */
    private void receivePreview(NbtCompound data, ServerPlayerEntity player) {
        UUID uuid = player.getUuid();
        if (!viewfinders.contains(uuid) || cameraHand(player) == null) return;
        long sequence = data.getLong("sequence");
        int index = data.getInt("index");
        int total = data.getInt("total");
        byte[] bytes = data.getByteArray("bytes");
        if (sequence <= 0 || !PreviewFrame.validChunk(index, total, bytes)) return;

        long now = System.currentTimeMillis();
        PendingPreview frame = pendingPreviews.get(uuid);
        if (frame == null || frame.sequence != sequence) {
            long previousSequence = previewSequences.getOrDefault(uuid, 0L);
            if (sequence <= previousSequence) return;
            if (isPreviewRelayRateLimited(now, previewLastRelayAt.get(uuid))) return;
            frame = new PendingPreview(sequence);
            pendingPreviews.put(uuid, frame);
            previewSequences.put(uuid, sequence);
        }
        if (frame.chunks[index] != null) return;
        frame.chunks[index] = bytes;
        frame.received++;
        if (frame.received != PreviewFrame.CHUNK_COUNT) return;

        pendingPreviews.remove(uuid);
        try {
            // Validate the complete fixed-size frame before any relay.
            PreviewFrame.join(frame.chunks);
            previewLastRelayAt.put(uuid, System.currentTimeMillis());
            broadcastPreview(player, sequence, frame.chunks);
        } catch (IllegalArgumentException exception) {
            PolaroidStoryMod.LOGGER.warn("Rejected malformed preview from {}: {}",
                    player.getNameForScoreboard(), exception.toString());
        }
    }

    private void broadcastPreview(ServerPlayerEntity photographer, long sequence, byte[][] chunks) {
        for (ServerPlayerEntity recipient : server.getPlayerManager().getPlayerList()) {
            if (recipient == photographer || recipient.getWorld() != photographer.getWorld()) continue;
            if (!isWithinGroupRadius(photographer.getPos().squaredDistanceTo(recipient.getPos()))) continue;
            for (int index = 0; index < chunks.length; index++) {
                NbtCompound part = new NbtCompound();
                part.putUuid("player", photographer.getUuid());
                part.putLong("sequence", sequence);
                part.putInt("index", index);
                part.putInt("total", chunks.length);
                part.putByteArray("bytes", chunks[index]);
                send(recipient, "preview", part);
            }
        }
    }

    private void broadcastPreviewState(UUID uuid, boolean active) {
        NbtCompound data = new NbtCompound();
        data.putUuid("player", uuid);
        data.putBoolean("active", active);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            send(player, "preview_state", data);
        }
    }

    private void receiveChunk(NbtCompound data, ServerPlayerEntity player) {
        UUID id = data.getUuid("id");
        PendingCapture capture = pending.get(id);
        if (capture == null || !capture.photographer.equals(player.getUuid())) {
            reject(player, id, "Сервер не ожидал эту фотографию. Повторите съёмку.");
            return;
        }
        int index = data.getInt("index");
        int total = data.getInt("total");
        byte[] bytes = data.getByteArray("bytes");
        if (total < 1 || total > 1024 || index < 0 || index >= total
                || bytes.length == 0 || bytes.length > CHUNK_SIZE) {
            failCapture(player, capture, "Повреждённая часть фотографии.");
            return;
        }
        if (capture.chunks == null) {
            capture.chunks = new byte[total][];
            capture.total = total;
        } else if (capture.total != total) {
            failCapture(player, capture, "Число частей фотографии изменилось.");
            return;
        }
        if (capture.chunks[index] != null) return;
        if (capture.byteCount + bytes.length > MAX_IMAGE_BYTES) {
            failCapture(player, capture, "Фотография превышает лимит 8 МБ.");
            return;
        }
        capture.chunks[index] = bytes;
        capture.byteCount += bytes.length;
        capture.received++;
        if (capture.received == capture.total) finishCapture(player, capture);
    }

    private void finishCapture(ServerPlayerEntity player, PendingCapture capture) {
        boolean shared = AchievementCatalog.isSharedPhoto(capture.metadata);
        boolean sleepShared = AchievementCatalog.isSharedSleepPhoto(capture.metadata);
        Set<UUID> firstRecipients = Set.of();
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream(capture.byteCount);
            for (byte[] chunk : capture.chunks) output.writeBytes(chunk);
            byte[] png = output.toByteArray();
            try {
                PhotoPng.validate(png);
            } catch (IllegalArgumentException exception) {
                failCapture(player, capture, exception.getMessage());
                return;
            }
            Files.createDirectories(photosDir);
            Path destination = photoPath(capture.metadata.id);
            Path temporary = photosDir.resolve(capture.metadata.id + ".tmp");
            Files.write(temporary, png);
            moveAtomically(temporary, destination);
            photos.add(capture.metadata);
            // Keep the chronological shutter order even when a later upload
            // finishes first; the earliest accepted shutter remains the first.
            photos.sort((left, right) -> Long.compare(right.timestamp, left.timestamp));
            // World storage is an append-only archive: never delete older PNGs.
            saveMetadata();
            pending.remove(capture.metadata.id);
            firstRecipients = evaluateFirstPhotoAdvancements(capture.metadata.id);
            if (shared) unlockSleepTaskIfNeeded();
            if (sleepShared) markSleepCompleted();
            broadcastAlbum();
            if (shared || sleepShared) broadcastStoryReveal(capture.metadata.id, player.getUuid());
            if (sleepShared) {
                notifySleepAchievement(capture.metadata);
                SleepCutsceneManager.onPhotoCaptured(player);
            }
            NbtCompound stored = new NbtCompound();
            stored.putUuid("id", capture.metadata.id);
            stored.putBoolean("shared", shared || sleepShared);
            stored.putBoolean("sleep", sleepShared);
            stored.putBoolean("portfolio", AchievementCatalog.PORTFOLIO_PAGE.equals(capture.metadata.page));
            stored.putBoolean("first", firstRecipients.contains(player.getUuid()));
            send(player, "stored", stored);
            PolaroidStoryMod.LOGGER.info("Stored photo {} shared={} sleep={} with {} participants; firstRecipients={}",
                    capture.metadata.id, shared, sleepShared, capture.metadata.participants.size(), firstRecipients.size());
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.error("Could not store photo", exception);
            failCapture(player, capture, "Не удалось сохранить фотографию на сервере.");
        }
    }

    private void notifySleepAchievement(PhotoMetadata photo) {
        if (photo == null || photo.participants == null) return;
        for (PhotoMetadata.Participant participant : photo.participants) {
            if (participant == null || participant.uuid == null) continue;
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(participant.uuid);
            if (online == null) continue;
            grantSleepAdvancement(online);
            NbtCompound notice = new NbtCompound();
            notice.putUuid("id", photo.id);
            notice.putString("page", AchievementCatalog.SLEEP_PAGE);
            send(online, "achievement", notice);
        }
    }

    /**
     * Grant the journey-start advancement to the earliest successful shared
     * shutter for each player, not to whichever PNG upload happened to finish first.
     * Earlier in-flight captures temporarily block later candidates.
     */
    private Set<UUID> evaluateFirstPhotoAdvancements(UUID currentPhotoId) {
        Map<UUID, PhotoMetadata> earliest = new HashMap<>();
        List<PhotoMetadata> chronological = new ArrayList<>(photos);
        chronological.sort((left, right) -> Long.compare(left.timestamp, right.timestamp));
        for (PhotoMetadata photo : chronological) {
            if (!AchievementCatalog.isSharedPhoto(photo)) continue;
            Set<UUID> participants = new HashSet<>();
            if (photo.photographer != null) participants.add(photo.photographer);
            if (photo.participants != null) {
                for (PhotoMetadata.Participant participant : photo.participants) {
                    if (participant != null && participant.uuid != null) participants.add(participant.uuid);
                }
            }
            for (UUID uuid : participants) earliest.putIfAbsent(uuid, photo);
        }

        Set<UUID> awardedOnCurrentPhoto = new HashSet<>();
        Identifier advancementId = Identifier.of("polaroid_story", "story/first_photo");
        var advancement = server.getAdvancementLoader().get(advancementId);
        for (Map.Entry<UUID, PhotoMetadata> entry : earliest.entrySet()) {
            UUID playerId = entry.getKey();
            PhotoMetadata firstPhoto = entry.getValue();
            if (firstPhotoAwarded.contains(playerId)) continue;
            boolean earlierPending = pending.values().stream().anyMatch(candidate ->
                    candidate.metadata.timestamp < firstPhoto.timestamp
                            && AchievementCatalog.isSharedPhoto(candidate.metadata)
                            && candidate.metadata.involves(playerId));
            if (earlierPending) continue;

            ServerPlayerEntity recipient = server.getPlayerManager().getPlayer(playerId);
            if (recipient == null) continue;
            boolean granted = advancement != null
                    && recipient.getAdvancementTracker().grantCriterion(advancement, "first_photo");
            // grantCriterion returns false if this player already has it; either
            // way, don't repeatedly retry or replay the custom notice.
            firstPhotoAwarded.add(playerId);
            if (!granted) continue;
            if (firstPhoto.id.equals(currentPhotoId)) awardedOnCurrentPhoto.add(playerId);
            NbtCompound notice = new NbtCompound();
            notice.putUuid("id", firstPhoto.id);
            send(recipient, "achievement", notice);
        }
        return awardedOnCurrentPhoto;
    }

    private void failCapture(ServerPlayerEntity player, PendingCapture capture, String reason) {
        pending.remove(capture.metadata.id);
        evaluateFirstPhotoAdvancements(null);
        reject(player, capture.metadata.id, reason);
    }

    private void reject(ServerPlayerEntity player, UUID id, String reason) {
        closeViewfinder(player, false);
        NbtCompound data = new NbtCompound();
        if (id != null) data.putUuid("id", id);
        data.putString("reason", reason);
        send(player, "reject", data);
    }

    private void tick() {
        Iterator<Map.Entry<UUID, Integer>> iterator = poses.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Integer> entry = iterator.next();
            int remaining = entry.getValue();
            if (remaining < 0) continue; // Persistent pose while the manual viewfinder is open.
            remaining--;
            if (remaining <= 0) {
                UUID uuid = entry.getKey();
                iterator.remove();
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
                if (player != null && player.getActiveItem().isOf(ModItems.CAMERA)) player.stopUsingItem();
                broadcastPose(uuid, false);
            } else {
                entry.setValue(remaining);
            }
        }
        long now = System.currentTimeMillis();
        boolean expiredCapture = pending.values().removeIf(capture -> now - capture.metadata.timestamp > 30000);
        if (expiredCapture) evaluateFirstPhotoAdvancements(null);
        pendingPreviews.entrySet().removeIf(entry -> now - entry.getValue().startedAt > 5000);
        previewLastRelayAt.entrySet().removeIf(entry -> now - entry.getValue() > 10000);
        cooldowns.entrySet().removeIf(entry -> now - entry.getValue() > CAPTURE_COOLDOWN_MS + 1_000L);
    }

    private void removePlayer(UUID uuid) {
        boolean wasActive = viewfinders.remove(uuid);
        poses.remove(uuid);
        cooldowns.remove(uuid);
        boolean removedCapture = pending.values().removeIf(capture -> capture.photographer.equals(uuid));
        if (removedCapture) evaluateFirstPhotoAdvancements(null);
        pendingPreviews.remove(uuid);
        previewSequences.remove(uuid);
        previewLastRelayAt.remove(uuid);
        if (wasActive) {
            broadcastPose(uuid, false);
            broadcastPreviewState(uuid, false);
        }
    }

    private void broadcastPose(UUID uuid, boolean active) {
        NbtCompound data = new NbtCompound();
        data.putUuid("player", uuid);
        data.putBoolean("active", active);
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) send(player, "pose", data);
    }

    private void sync(ServerPlayerEntity player) {
        sendPortfolioState(player);
        sendSleepState(player);
        if (portfolioUnlocked) grantPortfolioAdvancement(player);
        List<PhotoMetadata> visible = new ArrayList<>();
        for (PhotoMetadata photo : photos) {
            if (!AchievementCatalog.PORTFOLIO_PAGE.equals(photo.page)
                    || player.getUuid().equals(photo.photographer)) visible.add(photo);
        }
        int total = visible.size();
        int pages = Math.max(1, (total + ALBUM_SYNC_PAGE_SIZE - 1) / ALBUM_SYNC_PAGE_SIZE);
        for (int page = 0; page < pages; page++) {
            NbtCompound data = new NbtCompound();
            NbtList list = new NbtList();
            int first = page * ALBUM_SYNC_PAGE_SIZE;
            int end = Math.min(total, first + ALBUM_SYNC_PAGE_SIZE);
            for (int i = first; i < end; i++) list.add(visible.get(i).toNbt());
            data.put("photos", list);
            data.putInt("page", page);
            data.putInt("pages", pages);
            data.putInt("total", total);
            send(player, "album", data);
        }
        // A joining client also needs any already-active remote viewfinders.
        for (UUID uuid : viewfinders) {
            if (uuid.equals(player.getUuid())) continue;
            NbtCompound state = new NbtCompound();
            state.putUuid("player", uuid);
            state.putBoolean("active", true);
            send(player, "preview_state", state);
        }
    }

    private void broadcastAlbum() {
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) sync(player);
    }

    /** Story photos reveal to everyone online; the photographer already sees their local capture. */
    private void broadcastStoryReveal(UUID photoId, UUID photographer) {
        NbtCompound reveal = new NbtCompound();
        reveal.putUuid("id", photoId);
        for (ServerPlayerEntity online : server.getPlayerManager().getPlayerList()) {
            if (!online.getUuid().equals(photographer)) send(online, "reveal", reveal.copy());
        }
    }

    private void editPortfolio(NbtCompound data, ServerPlayerEntity player) {
        if (!data.containsUuid("id")) return;
        PhotoMetadata photo = findPhoto(data.getUuid("id"));
        if (photo == null || !AchievementCatalog.PORTFOLIO_PAGE.equals(photo.page)
                || !player.getUuid().equals(photo.photographer)) return;
        photo.caption = cleanUserText(data.getString("caption"), 48);
        photo.description = cleanUserText(data.getString("description"), 320);
        try {
            saveMetadata();
            sync(player);
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.error("Could not save portfolio caption for {}", photo.id, exception);
        }
    }

    private static String cleanUserText(String value, int maxLength) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cntrl}]", "").replace('\u00A7', ' ')
                .trim();
        return cleaned.length() <= maxLength ? cleaned : cleaned.substring(0, maxLength);
    }

    private void sendImage(NbtCompound data, ServerPlayerEntity player) {
        UUID id = data.getUuid("id");
        PhotoMetadata photo = findPhoto(id);
        if (photo == null || (AchievementCatalog.PORTFOLIO_PAGE.equals(photo.page)
                && !player.getUuid().equals(photo.photographer))) return;
        try {
            byte[] bytes = Files.readAllBytes(photoPath(id));
            if (bytes.length > MAX_IMAGE_BYTES) throw new IOException("Image too large");
            int total = Math.max(1, (bytes.length + CHUNK_SIZE - 1) / CHUNK_SIZE);
            for (int index = 0; index < total; index++) {
                int start = index * CHUNK_SIZE;
                int length = Math.min(CHUNK_SIZE, bytes.length - start);
                byte[] chunk = new byte[length];
                System.arraycopy(bytes, start, chunk, 0, length);
                NbtCompound part = new NbtCompound();
                part.putUuid("id", id);
                part.putInt("index", index);
                part.putInt("total", total);
                part.putByteArray("bytes", chunk);
                send(player, "chunk", part);
            }
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.warn("Could not send photo {}: {}", id, exception.toString());
        }
    }

    private PhotoMetadata findPhoto(UUID id) {
        for (PhotoMetadata photo : photos) if (photo.id.equals(id)) return photo;
        return null;
    }

    private Path photoPath(UUID id) { return photosDir.resolve(id + ".png"); }

    private void loadPortfolioState() {
        try {
            if (Files.exists(portfolioStateFile)) {
                JsonObject state = GSON.fromJson(Files.readString(portfolioStateFile), JsonObject.class);
                portfolioUnlocked = state != null && state.has("unlocked") && state.get("unlocked").getAsBoolean();
            }
        } catch (RuntimeException | IOException exception) {
            PolaroidStoryMod.LOGGER.warn("Could not load portfolio state: {}", exception.toString());
            portfolioUnlocked = false;
        }
    }

    private void loadTasksState() {
        try {
            if (Files.exists(tasksStateFile)) {
                JsonObject state = GSON.fromJson(Files.readString(tasksStateFile), JsonObject.class);
                if (state != null) {
                    sleepTaskUnlocked = state.has("sleepUnlocked") && state.get("sleepUnlocked").getAsBoolean();
                    sleepCompleted = state.has("sleepCompleted") && state.get("sleepCompleted").getAsBoolean();
                }
            }
        } catch (RuntimeException | IOException exception) {
            PolaroidStoryMod.LOGGER.warn("Could not load tasks state: {}", exception.toString());
            sleepTaskUnlocked = false;
            sleepCompleted = false;
        }
    }

    private void saveTasksState() {
        try {
            Files.createDirectories(root);
            JsonObject state = new JsonObject();
            state.addProperty("sleepUnlocked", sleepTaskUnlocked);
            state.addProperty("sleepCompleted", sleepCompleted);
            Files.writeString(tasksStateFile, GSON.toJson(state));
        } catch (IOException exception) {
            PolaroidStoryMod.LOGGER.error("Could not save tasks state", exception);
        }
    }

    private void load() {
        try {
            Files.createDirectories(photosDir);
            if (!Files.exists(metadataFile)) return;
            List<PhotoMetadata> loaded = GSON.fromJson(Files.readString(metadataFile), PHOTO_LIST_TYPE);
            if (loaded == null) return;
            for (PhotoMetadata photo : loaded) {
                if (photo != null && photo.id != null && Files.exists(photoPath(photo.id))) photos.add(photo);
            }
            photos.sort((a, b) -> Long.compare(b.timestamp, a.timestamp));
        } catch (Exception exception) {
            PolaroidStoryMod.LOGGER.error("Could not load Polaroid album", exception);
        }
    }

    private void saveMetadata() throws IOException {
        Files.createDirectories(root);
        Path temporary = root.resolve("album.json.tmp");
        Files.writeString(temporary, GSON.toJson(photos, PHOTO_LIST_TYPE));
        moveAtomically(temporary, metadataFile);
    }

    private static void moveAtomically(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Hand cameraHand(ServerPlayerEntity player) {
        if (player.getMainHandStack().isOf(ModItems.CAMERA)) return Hand.MAIN_HAND;
        if (player.getOffHandStack().isOf(ModItems.CAMERA)) return Hand.OFF_HAND;
        return null;
    }

    private static void send(ServerPlayerEntity player, String action, NbtCompound data) {
        ServerPlayNetworking.send(player, PolaroidPackets.s2c(action, data));
    }

    private static final class PendingPreview {
        private final long sequence;
        private final long startedAt = System.currentTimeMillis();
        private final byte[][] chunks = new byte[PreviewFrame.CHUNK_COUNT][];
        private int received;

        private PendingPreview(long sequence) {
            this.sequence = sequence;
        }
    }

    private static final class PendingCapture {
        private final PhotoMetadata metadata;
        private final UUID photographer;
        private byte[][] chunks;
        private int total;
        private int received;
        private int byteCount;

        private PendingCapture(PhotoMetadata metadata, UUID photographer) {
            this.metadata = metadata;
            this.photographer = photographer;
        }
    }
}
