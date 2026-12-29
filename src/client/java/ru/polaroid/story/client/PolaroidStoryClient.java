package ru.polaroid.story.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.TypedActionResult;
import org.lwjgl.glfw.GLFW;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.network.PolaroidPackets;

public final class PolaroidStoryClient implements ClientModInitializer {
    private static KeyBinding albumKey;
    private static KeyBinding skillTreeKey;

    public static String albumKeyLabel() {
        return keyLabel(albumKey, "B");
    }

    public static String skillTreeKeyLabel() {
        return keyLabel(skillTreeKey, "J");
    }

    private static String keyLabel(KeyBinding binding, String fallback) {
        if (binding == null) return fallback;
        String translation = binding.getBoundKeyTranslationKey();
        int separator = translation.lastIndexOf('.');
        String key = separator >= 0 ? translation.substring(separator + 1) : translation;
        return key.toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    public void onInitializeClient() {
        CameraWorldModel.register();
        // Deliberately no capture key binding: RMB opens the selfie viewfinder,
        // Esc closes it, and R remains an unbound ordinary keyboard key.
        albumKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.polaroid_story.album", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_B, "category.polaroid_story"));
        skillTreeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.polaroid_story.skill_tree", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "category.polaroid_story"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (albumKey.wasPressed()) PhotoClient.openAlbum();
            while (skillTreeKey.wasPressed()) {
                if (!StoryCutsceneClient.isActive() && !SleepCutsceneClient.isActive()
                        && !PhotoClient.isViewfinderActive() && client.player != null) {
                    if (client.currentScreen instanceof StorySkillTreeScreen) {
                        client.setScreen(null);
                    } else if (client.currentScreen == null) {
                        AlbumClient.requestSync();
                        client.setScreen(new StorySkillTreeScreen());
                    }
                }
            }
            PhotoClient.tick(client);
            PreviewClient.tick(client);
            StoryCutsceneClient.tick(client);
            SleepCutsceneClient.tick(client);
            CutsceneCinematicClient.tick(client);
        });

        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack stack = player.getStackInHand(hand);
            MinecraftClient client = MinecraftClient.getInstance();
            if (world.isClient && player == client.player) {
                if (stack.isOf(ModItems.CAMERA)) {
                    // Clicks from before/during the pickup cutscene must not open the
                    // viewfinder once the cinematic ends and the camera is in hand.
                    if (!StoryCutsceneClient.isActive() && !SleepCutsceneClient.isActive()
                            && !PhotoClient.isCameraOpenBlocked()) {
                        PhotoClient.startCapture(hand);
                    }
                } else if (stack.isOf(ModItems.ALBUM)) {
                    PhotoClient.openAlbum();
                }
            }
            return TypedActionResult.pass(stack);
        });

        ClientPlayNetworking.registerGlobalReceiver(PolaroidPackets.S2C.ID, (packet, context) -> {
            NbtCompound data = packet.data();
            switch (packet.action()) {
                case "album" -> AlbumClient.receiveAlbum(data);
                case "chunk" -> AlbumClient.receiveChunk(data);
                case "pose" -> PhotoClient.receivePose(data);
                case "preview_state" -> PreviewClient.receiveState(data);
                case "preview" -> PreviewClient.receiveChunk(data);
                case "accepted" -> PhotoClient.accepted(data.getUuid("id"));
                case "reject" -> PhotoClient.rejected(data.containsUuid("id") ? data.getUuid("id") : null,
                        data.getString("reason"));
                case "stored" -> PhotoClient.stored(data);
                case "reveal" -> PhotoClient.revealToClient(data.getUuid("id"));
                case "portfolio_state" -> AlbumClient.setPortfolioUnlocked(data.getBoolean("unlocked"));
                case "sleep_state" -> AlbumClient.setSleepState(
                        data.getBoolean("unlocked"), data.getBoolean("completed"));
                case "sleep_cutscene_start" -> MinecraftClient.getInstance().execute(() ->
                        SleepCutsceneClient.start(data));
                case "sleep_cutscene_photo_done" -> MinecraftClient.getInstance().execute(
                        SleepCutsceneClient::onPhotoDone);
                case "sleep_cutscene_auto_shutter" -> MinecraftClient.getInstance().execute(
                        SleepCutsceneClient::triggerAutoShutter);
                case "sleep_hand_pose" -> MinecraftClient.getInstance().execute(() ->
                        SleepCutsceneClient.receiveRemoteHandPose(data));
                case "sleep_cutscene_end" -> MinecraftClient.getInstance().execute(() -> {
                    SleepCutsceneClient.clear();
                    FriendAchievementClient.onSleepCutsceneEnded();
                });
                case "achievement" -> FriendAchievementClient.receive(data);
                case "story_camera_cutscene" -> MinecraftClient.getInstance().execute(() ->
                        StoryCutsceneClient.start(new net.minecraft.util.math.BlockPos(
                                data.getInt("x"), data.getInt("y"), data.getInt("z")),
                                data.contains("duration") ? data.getInt("duration") : 140));
                case "pocket_backpack" -> MinecraftClient.getInstance().execute(() -> {
                    if (data.containsUuid("player")) {
                        PocketCameraBackpackFeature.setRemoteBackpack(data.getUuid("player"), data.getBoolean("hasCamera"));
                    }
                });
                case "screen_shake" -> MinecraftClient.getInstance().execute(() ->
                        ScreenShakeClient.shake(data.getFloat("intensity"), data.getInt("duration")));
                case "cutscene_cinematic" -> MinecraftClient.getInstance().execute(() ->
                        CutsceneCinematicClient.handlePacket(data));
                case "story_camera_pickup" -> MinecraftClient.getInstance().execute(() -> {
                    StoryCutsceneClient.clear();
                    MinecraftClient.getInstance().gameRenderer.showFloatingItem(new ItemStack(ModItems.CAMERA));
                });
                default -> PolaroidStoryMod.LOGGER.warn("Unknown client action: {}", packet.action());
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            FriendAchievementClient.clear();
            PhotoClient.clear();
            PreviewClient.clear();
            CapturePresentationClient.clear();
            AlbumClient.clear();
            StoryCutsceneClient.clear();
            SleepCutsceneClient.clear();
            PocketCameraBackpackFeature.clear();
            ScreenShakeClient.clear();
            CutsceneCinematicClient.clear();
        });
    }
}
