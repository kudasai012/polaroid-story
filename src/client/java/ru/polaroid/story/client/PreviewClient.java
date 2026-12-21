package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.Identifier;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.album.PreviewFrame;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/** Receives and draws the bounded live preview sent by a nearby photographer. */
public final class PreviewClient {
    private static final Map<UUID, Stream> STREAMS = new HashMap<>();

    private PreviewClient() {}

    public static void receiveState(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> receiveStateOnClient(client, data));
    }

    public static void receiveChunk(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        // NativeImage and TextureManager are render-thread objects.  Fabric's
        // receiver may be called by the network thread, so marshal the complete
        // operation rather than only the final texture upload.
        client.execute(() -> receiveChunkOnClient(client, data));
    }

    private static void receiveStateOnClient(MinecraftClient client, NbtCompound data) {
        try {
            UUID uuid = data.getUuid("player");
            if (client.player != null && client.player.getUuid().equals(uuid)) return;
            if (data.getBoolean("active")) {
                Stream stream = STREAMS.get(uuid);
                if (stream == null) {
                    if (STREAMS.size() >= PreviewFrame.MAX_STREAMS_PER_CLIENT) return;
                    stream = new Stream(uuid);
                    STREAMS.put(uuid, stream);
                }
                stream.active = true;
                stream.lastPacketAt = System.currentTimeMillis();
            } else {
                removeStream(client, uuid);
            }
        } catch (RuntimeException exception) {
            PolaroidStoryMod.LOGGER.warn("Rejected malformed preview state: {}", exception.toString());
        }
    }

    private static void receiveChunkOnClient(MinecraftClient client, NbtCompound data) {
        UUID uuid = null;
        try {
            uuid = data.getUuid("player");
            if (client.player != null && client.player.getUuid().equals(uuid)) return;
            long sequence = data.getLong("sequence");
            int index = data.getInt("index");
            int total = data.getInt("total");
            byte[] bytes = data.getByteArray("bytes");
            if (sequence <= 0 || !PreviewFrame.validChunk(index, total, bytes)) return;

            Stream stream = STREAMS.get(uuid);
            if (stream == null) {
                if (STREAMS.size() >= PreviewFrame.MAX_STREAMS_PER_CLIENT) return;
                stream = new Stream(uuid);
                STREAMS.put(uuid, stream);
            }
            long now = System.currentTimeMillis();
            stream.active = true;
            stream.lastPacketAt = now;
            byte[] frame = stream.reassembly.accept(sequence, index, total, bytes);
            if (frame == null) return;

            installFrame(client, stream, frame);
            stream.lastFrameAt = now;
        } catch (RuntimeException exception) {
            PolaroidStoryMod.LOGGER.warn("Rejected malformed preview frame: {}", exception.toString());
            if (uuid != null) removeStream(client, uuid);
        }
    }

    private static void installFrame(MinecraftClient client, Stream stream, byte[] frame) {
        int[] pixels = PreviewFrame.unpackPixels(frame);
        if (stream.texture == null) {
            NativeImage image = new NativeImage(PreviewFrame.WIDTH, PreviewFrame.HEIGHT, false);
            NativeImageBackedTexture texture = null;
            try {
                texture = new NativeImageBackedTexture(image);
                texture.setFilter(true, false);
                Identifier id = client.getTextureManager().registerDynamicTexture(
                        "polaroid_preview_" + stream.owner.toString().replace("-", ""), texture);
                stream.texture = texture;
                stream.textureId = id;
            } catch (RuntimeException exception) {
                if (texture != null) texture.close();
                else image.close();
                throw exception;
            }
        }
        NativeImage image = stream.texture.getImage();
        if (image == null || image.getWidth() != PreviewFrame.WIDTH
                || image.getHeight() != PreviewFrame.HEIGHT) {
            throw new IllegalStateException("Preview texture has an invalid image");
        }
        for (int y = 0; y < PreviewFrame.HEIGHT; y++) {
            for (int x = 0; x < PreviewFrame.WIDTH; x++) {
                image.setColor(x, y, pixels[y * PreviewFrame.WIDTH + x]);
            }
        }
        stream.texture.upload();
        stream.hasFrame = true;
    }

    public static void tick(MinecraftClient client) {
        if (client.world == null) {
            clear();
            return;
        }
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Stream>> iterator = STREAMS.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Stream> entry = iterator.next();
            Stream stream = entry.getValue();
            if (now - stream.lastPacketAt > 10_000L) {
                destroyStream(client, stream);
                iterator.remove();
            }
        }
    }

    /** Draws the monitor over the normal HUD when no screen is open. */
    public static void renderOverlay(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen != null) return;
        drawSelectedOverlay(context, client);
    }

    /** Chat is drawn after the HUD, so place the monitor on top of the open chat screen. */
    public static void renderChatOverlay(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (!(client.currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen)) return;
        drawSelectedOverlay(context, client);
    }

    private static void drawSelectedOverlay(DrawContext context, MinecraftClient client) {
        if (client.player == null || client.world == null) return;
        UUID selectedId = null;
        AbstractClientPlayerEntity selectedPlayer = null;
        Stream selected = null;
        double nearest = Double.MAX_VALUE;
        for (Map.Entry<UUID, Stream> entry : STREAMS.entrySet()) {
            Stream stream = entry.getValue();
            if (!stream.active) continue;
            AbstractClientPlayerEntity player = findPlayer(client, entry.getKey());
            if (player == null || player == client.player) continue;
            double distance = client.player.getPos().squaredDistanceTo(player.getPos());
            if (!AlbumServer.isWithinGroupRadius(distance) || distance >= nearest) continue;
            nearest = distance;
            selectedId = entry.getKey();
            selectedPlayer = player;
            selected = stream;
        }
        if (selected == null || selectedPlayer == null || selectedId == null) return;

        int width = client.getWindow().getScaledWidth();
        int height = client.getWindow().getScaledHeight();
        int margin = Math.max(6, Math.min(14, width / 80));
        int header = width < 640 || height < 420 ? 15 : 19;
        int imageWidth = Math.max(64, Math.min(240, width / 4));
        imageWidth = Math.min(imageWidth, Math.max(32, width - margin * 2 - 8));
        int imageHeight = imageWidth * 3 / 4;
        int totalHeight = header + imageHeight + 8;
        int availableHeight = Math.max(32, height - margin * 2);
        if (totalHeight > availableHeight) {
            imageHeight = Math.max(24, availableHeight - header - 8);
            imageWidth = imageHeight * 4 / 3;
            totalHeight = header + imageHeight + 8;
        }
        int windowWidth = imageWidth + 8;
        int x = width - margin - windowWidth;
        int y = margin;
        int imageX = x + 4;
        int imageY = y + header + 4;

        context.fill(x + 3, y + 3, x + windowWidth + 3, y + totalHeight + 3, 0x70000000);
        context.fill(x, y, x + windowWidth, y + totalHeight, 0xFF101827);
        context.fill(x + 2, y + 2, x + windowWidth - 2, y + totalHeight - 2, 0xFFF6E7C8);
        context.fill(x + 2, y + 2, x + windowWidth - 2, y + header, 0xFF17243A);
        long now = System.currentTimeMillis();
        boolean live = selected.hasFrame && now - selected.lastFrameAt < 1_500L;
        context.fill(x + 7, y + 6, x + 11, y + 10, live ? 0xFF69DB7C : 0xFFE9C46A);
        String name = selectedPlayer.getName().getString();
        String title = (live ? "LIVE  " : "WAIT  ") + name;
        String fitted = client.textRenderer.trimToWidth(title,
                Math.max(0, windowWidth - 20));
        context.drawText(client.textRenderer, fitted, x + 15, y + 5, 0xFFFFFDF4, false);

        if (selected.hasFrame && selected.textureId != null) {
            context.drawTexture(selected.textureId, imageX, imageY, imageWidth, imageHeight,
                    0, 0, PreviewFrame.WIDTH, PreviewFrame.HEIGHT,
                    PreviewFrame.WIDTH, PreviewFrame.HEIGHT);
        } else {
            context.fill(imageX, imageY, imageX + imageWidth, imageY + imageHeight, 0xFF22334B);
            context.drawCenteredTextWithShadow(client.textRenderer, "ЖДЁМ КАДР…",
                    imageX + imageWidth / 2, imageY + imageHeight / 2 - 4, 0xFFF6E7C8);
        }
        context.fill(x + 4, y + totalHeight - 4, x + windowWidth - 4, y + totalHeight - 2,
                live ? 0xFF2A9D8F : 0xFFE9C46A);
    }

    private static AbstractClientPlayerEntity findPlayer(MinecraftClient client, UUID uuid) {
        for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
            if (player.getUuid().equals(uuid)) return player;
        }
        return null;
    }

    public static void clear() {
        MinecraftClient client = MinecraftClient.getInstance();
        for (UUID uuid : new ArrayList<>(STREAMS.keySet())) removeStream(client, uuid);
    }

    private static void removeStream(MinecraftClient client, UUID uuid) {
        Stream stream = STREAMS.remove(uuid);
        if (stream != null) destroyStream(client, stream);
    }

    private static void destroyStream(MinecraftClient client, Stream stream) {
        if (stream.textureId != null) {
            client.getTextureManager().destroyTexture(stream.textureId);
            stream.textureId = null;
            stream.texture = null;
        } else if (stream.texture != null) {
            stream.texture.close();
            stream.texture = null;
        }
        stream.reassembly.reset();
        stream.hasFrame = false;
    }

    private static final class Stream {
        private final UUID owner;
        private boolean active;
        private boolean hasFrame;
        private long lastPacketAt = System.currentTimeMillis();
        private long lastFrameAt;
        private final PreviewFrame.Reassembly reassembly = new PreviewFrame.Reassembly();
        private NativeImageBackedTexture texture;
        private Identifier textureId;

        private Stream(UUID owner) {
            this.owner = owner;
        }
    }
}
