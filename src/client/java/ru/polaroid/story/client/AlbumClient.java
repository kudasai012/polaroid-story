package ru.polaroid.story.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.util.Identifier;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.album.AchievementCatalog;
import ru.polaroid.story.album.PhotoMetadata;
import ru.polaroid.story.album.PhotoPng;
import ru.polaroid.story.network.PolaroidPackets;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AlbumClient {
    private static final List<PhotoMetadata> PHOTOS = new ArrayList<>();
    private static final Map<UUID, Identifier> TEXTURES = new HashMap<>();
    private static final Map<UUID, IncomingImage> INCOMING = new HashMap<>();
    private static final Map<UUID, Long> REQUESTS = new HashMap<>();
    private static final List<PhotoMetadata> SYNC_BUFFER = new ArrayList<>();
    private static int syncNextPage;
    private static int syncPages = -1;
    private static int syncTotal = -1;
    private static boolean portfolioUnlocked;
    private static boolean sleepTaskUnlocked;
    private static boolean sleepCompleted;

    private AlbumClient() {}

    public static void requestSync() {
        ClientPlayNetworking.send(PolaroidPackets.c2s("sync"));
    }

    public static void updatePortfolioText(UUID id, String caption, String description) {
        NbtCompound data = new NbtCompound();
        data.putUuid("id", id);
        data.putString("caption", caption == null ? "" : caption);
        data.putString("description", description == null ? "" : description);
        ClientPlayNetworking.send(PolaroidPackets.c2s("edit_portfolio", data));
    }

    public static boolean isPortfolioUnlocked() { return portfolioUnlocked; }
    public static void setPortfolioUnlocked(boolean unlocked) { portfolioUnlocked = unlocked; }

    public static boolean isSleepTaskUnlocked() { return sleepTaskUnlocked; }
    public static boolean isSleepCompleted() { return sleepCompleted; }
    public static void setSleepState(boolean unlocked, boolean completed) {
        sleepTaskUnlocked = unlocked;
        sleepCompleted = completed;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen instanceof AlbumScreen screen) screen.photosChanged();
    }

    public static List<PhotoMetadata> photos(boolean personal, UUID player) {
        List<PhotoMetadata> result = new ArrayList<>();
        for (PhotoMetadata photo : PHOTOS) {
            boolean privatePortfolio = AchievementCatalog.PORTFOLIO_PAGE.equals(photo.page);
            if (personal) {
                if (privatePortfolio && player != null && player.equals(photo.photographer)) result.add(photo);
            } else if (!privatePortfolio) {
                result.add(photo);
            }
        }
        return result;
    }

    public static PhotoMetadata find(UUID id) {
        for (PhotoMetadata photo : PHOTOS) if (photo.id.equals(id)) return photo;
        return null;
    }

    public static Identifier texture(UUID id) { return TEXTURES.get(id); }
    public static boolean loading(UUID id) { return INCOMING.containsKey(id) || REQUESTS.containsKey(id); }

    public static void ensureImage(UUID id) {
        if (TEXTURES.containsKey(id) || INCOMING.containsKey(id)) return;
        long now = System.currentTimeMillis();
        Long previous = REQUESTS.get(id);
        if (previous != null && now - previous < 5000) return;
        REQUESTS.put(id, now);
        NbtCompound data = new NbtCompound();
        data.putUuid("id", id);
        ClientPlayNetworking.send(PolaroidPackets.c2s("request_image", data));
    }

    public static void receiveAlbum(NbtCompound data) {
        // Older/single-packet peers remain accepted, while the current server
        // sends ordered pages so an append-only world archive cannot exceed one
        // custom-payload packet.
        if (!data.contains("page")) {
            resetSync();
            applyPhotos(readPhotos(data));
            return;
        }
        int page = data.getInt("page");
        int pages = data.getInt("pages");
        int total = data.getInt("total");
        if (pages < 1 || pages > 100_000 || total < 0 || page < 0 || page >= pages) {
            resetSync();
            return;
        }
        if (page == 0) {
            SYNC_BUFFER.clear();
            syncNextPage = 0;
            syncPages = pages;
            syncTotal = total;
        }
        if (syncPages != pages || syncTotal != total || page != syncNextPage) {
            resetSync();
            return;
        }
        List<PhotoMetadata> part = readPhotos(data);
        if (part.size() > AlbumServer.ALBUM_SYNC_PAGE_SIZE) {
            resetSync();
            return;
        }
        SYNC_BUFFER.addAll(part);
        syncNextPage++;
        if (syncNextPage == pages) {
            List<PhotoMetadata> updated = new ArrayList<>(SYNC_BUFFER);
            resetSync();
            applyPhotos(updated);
        }
    }

    private static List<PhotoMetadata> readPhotos(NbtCompound data) {
        List<PhotoMetadata> result = new ArrayList<>();
        NbtList list = data.getList("photos", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            try {
                result.add(PhotoMetadata.fromNbt(list.getCompound(i)));
            } catch (RuntimeException exception) {
                PolaroidStoryMod.LOGGER.warn("Skipped malformed photo metadata: {}", exception.toString());
            }
        }
        return result;
    }

    private static void applyPhotos(List<PhotoMetadata> updated) {
        PHOTOS.clear();
        PHOTOS.addAll(updated);
        Set<UUID> retained = new HashSet<>();
        for (PhotoMetadata photo : updated) retained.add(photo.id);
        for (UUID id : new HashSet<>(TEXTURES.keySet())) {
            if (!retained.contains(id)) destroyTexture(id);
        }
        INCOMING.keySet().retainAll(retained);
        REQUESTS.keySet().retainAll(retained);
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen instanceof AlbumScreen screen) screen.photosChanged();
    }

    private static void resetSync() {
        SYNC_BUFFER.clear();
        syncNextPage = 0;
        syncPages = -1;
        syncTotal = -1;
    }

    public static void receiveChunk(NbtCompound data) {
        try {
            UUID id = data.getUuid("id");
            if (TEXTURES.containsKey(id)) return;
            // Only buffer images this client actually requested. A remote peer must
            // not be able to create an unbounded number of partial native images.
            if (!REQUESTS.containsKey(id) && !INCOMING.containsKey(id)) return;
            int index = data.getInt("index");
            int total = data.getInt("total");
            byte[] bytes = data.getByteArray("bytes");
            if (total < 1 || total > 1024 || index < 0 || index >= total
                    || bytes.length == 0 || bytes.length > AlbumServer.CHUNK_SIZE) return;
            IncomingImage incoming = INCOMING.computeIfAbsent(id, ignored -> new IncomingImage(total));
            if (incoming.chunks.length != total) {
                INCOMING.remove(id);
                return;
            }
            if (incoming.chunks[index] != null) return;
            if (incoming.byteCount + bytes.length > AlbumServer.MAX_IMAGE_BYTES) {
                INCOMING.remove(id);
                REQUESTS.remove(id);
                return;
            }
            incoming.chunks[index] = bytes;
            incoming.byteCount += bytes.length;
            incoming.received++;
            REQUESTS.remove(id);
            if (incoming.received == total) {
                ByteArrayOutputStream output = new ByteArrayOutputStream(incoming.byteCount);
                for (byte[] chunk : incoming.chunks) output.writeBytes(chunk);
                INCOMING.remove(id);
                installTexture(id, output.toByteArray());
            }
        } catch (RuntimeException exception) {
            PolaroidStoryMod.LOGGER.warn("Rejected malformed image chunk: {}", exception.toString());
        }
    }

    private static void installTexture(UUID id, byte[] bytes) {
        MinecraftClient client = MinecraftClient.getInstance();
        NativeImage image = null;
        NativeImageBackedTexture texture = null;
        boolean installed = false;
        try {
            PhotoPng.validate(bytes);
            // NativeImage.read(byte[]) allocates the complete file on LWJGL's native MemoryStack.
            // The InputStream overload uses TextureUtil.readResource: a temporary direct
            // buffer from MemoryUtil.memAlloc, freed by NativeImage.read in a finally block.
            // Validate first so malformed dimensions never reach the native decoder.
            try (InputStream input = new ByteArrayInputStream(bytes)) {
                image = NativeImage.read(input);
            }
            texture = new NativeImageBackedTexture(image);
            Identifier textureId = client.getTextureManager().registerDynamicTexture(
                    "polaroid_" + id.toString().replace("-", ""), texture);
            Identifier old = TEXTURES.put(id, textureId);
            if (old != null) client.getTextureManager().destroyTexture(old);
            installed = true;
            PhotoClient.imageInstalled(id);
        } catch (IOException | RuntimeException exception) {
            REQUESTS.remove(id);
            PolaroidStoryMod.LOGGER.warn("Could not decode photo {}: {}", id, exception.toString());
        } finally {
            // NativeImageBackedTexture owns and closes its image after a successful install.
            if (!installed) {
                if (texture != null) texture.close();
                else if (image != null) image.close();
            }
        }
    }

    public static void clear() {
        PHOTOS.clear();
        portfolioUnlocked = false;
        sleepTaskUnlocked = false;
        sleepCompleted = false;
        resetSync();
        INCOMING.clear();
        REQUESTS.clear();
        for (UUID id : new HashSet<>(TEXTURES.keySet())) destroyTexture(id);
    }

    private static void destroyTexture(UUID id) {
        Identifier texture = TEXTURES.remove(id);
        if (texture != null) MinecraftClient.getInstance().getTextureManager().destroyTexture(texture);
    }

    private static final class IncomingImage {
        private final byte[][] chunks;
        private int received;
        private int byteCount;
        private IncomingImage(int total) { this.chunks = new byte[total][]; }
    }
}
