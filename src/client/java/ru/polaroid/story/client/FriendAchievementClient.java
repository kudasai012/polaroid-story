package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.sound.SoundEvents;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.album.AchievementCatalog;

import java.util.UUID;

/**
 * Displays story achievement notifications as a top-right toast with a distinct
 * audio cue scaled to the achievement's rarity (common -> rare -> epic -> mythic).
 */
public final class FriendAchievementClient {
    private static UUID pendingId;
    private static String pendingPage;

    private FriendAchievementClient() {}

    public static void receive(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            try {
                UUID id = data.getUuid("id");
                String page = data.contains("page") ? data.getString("page") : AchievementCatalog.FRIENDS_PAGE;
                if (client.player == null) return;
                AlbumClient.ensureImage(id);
                if (SleepCutsceneClient.isActive()) {
                    pendingId = id;
                    pendingPage = page;
                    return;
                }
                showToast(client, page);
            } catch (RuntimeException exception) {
                PolaroidStoryMod.LOGGER.warn("Rejected malformed achievement: {}", exception.toString());
            }
        });
    }

    public static void onSleepCutsceneEnded() {
        if (pendingId == null) return;
        UUID id = pendingId;
        String page = pendingPage == null ? AchievementCatalog.SLEEP_PAGE : pendingPage;
        pendingId = null;
        pendingPage = null;
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (client.player == null) return;
            AlbumClient.ensureImage(id);
            showToast(client, page);
        });
    }

    public static int rarityForPage(String page) {
        if (AchievementCatalog.SLEEP_PAGE.equals(page)) return 1; // rare blue
        if ("mythic".equals(page)) return 3;
        if ("epic".equals(page)) return 2;
        return 0; // common
    }

    public static void playRaritySound(MinecraftClient client, int rarity) {
        var sounds = client.getSoundManager();
        switch (rarity) {
            case 3 -> { // Mythic finale: grand layered celestial chord
                sounds.play(PositionedSoundInstance.master(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 0.85f));
                sounds.play(PositionedSoundInstance.master(SoundEvents.BLOCK_BEACON_ACTIVATE, 0.55f, 1.15f));
                sounds.play(PositionedSoundInstance.master(SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, 0.85f, 1.4f));
            }
            case 2 -> { // Epic: triumphant chime + warm bell
                sounds.play(PositionedSoundInstance.master(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 0.72f));
                sounds.play(PositionedSoundInstance.master(SoundEvents.BLOCK_BELL_USE, 0.50f, 1.1f));
            }
            case 1 -> { // Rare (blue, e.g. Quiet Night): sparkling crystalline chord
                sounds.play(PositionedSoundInstance.master(SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME, 0.95f, 1.0f));
                sounds.play(PositionedSoundInstance.master(SoundEvents.ENTITY_PLAYER_LEVELUP, 0.45f, 1.35f));
            }
            default -> // Common: gentle warm pickup chime
                    sounds.play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.15f));
        }
    }

    private static void showToast(MinecraftClient client, String page) {
        int rarity = rarityForPage(page);
        client.getToastManager().add(new StoryAchievementToast(page, rarity));
        playRaritySound(client, rarity);
    }

    public static void clear() {
        pendingId = null;
        pendingPage = null;
    }
}
