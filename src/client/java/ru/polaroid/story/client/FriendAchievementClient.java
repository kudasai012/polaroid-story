package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.nbt.NbtCompound;
import ru.polaroid.story.PolaroidStoryMod;

import java.util.UUID;

/** Marshals the one-time server notification onto the render thread. */
public final class FriendAchievementClient {
    private FriendAchievementClient() {}

    public static void receive(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            try {
                UUID id = data.getUuid("id");
                if (client.player == null || client.currentScreen instanceof FriendAchievementScreen) return;
                AlbumClient.ensureImage(id);
                client.setScreen(new FriendAchievementScreen(id, client.currentScreen));
            } catch (RuntimeException exception) {
                PolaroidStoryMod.LOGGER.warn("Rejected malformed friends achievement: {}", exception.toString());
            }
        });
    }

    public static void clear() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.currentScreen instanceof FriendAchievementScreen screen) screen.discard();
    }
}
