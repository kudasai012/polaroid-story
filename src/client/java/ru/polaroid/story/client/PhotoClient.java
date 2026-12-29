package ru.polaroid.story.client;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.item.ItemStack;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Arm;
import net.minecraft.util.Identifier;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PocketInventoryAccess;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.album.AlbumServer;
import ru.polaroid.story.album.PhotoPng;
import ru.polaroid.story.album.PreviewFrame;
import ru.polaroid.story.network.PolaroidPackets;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.UUID;

public final class PhotoClient {
    private static final float MIN_PITCH = -85.0f;
    private static final float MAX_PITCH = 85.0f;
    private static final float MAX_SELFIE_YAW_OFFSET = 32.0f;
    private static final float MIN_SELFIE_PITCH_OFFSET = -18.0f;
    private static final float MAX_SELFIE_PITCH_OFFSET = 24.0f;
    private static final double CAMERA_ARM_LENGTH = 0.75;
    private static final double CAMERA_LENS_OFFSET = 0.16;
    private static final double MIN_SELFIE_FOV = 100.0;
    private static final long ACCEPT_TIMEOUT_MS = 6000;
    private static final long POSE_TRANSITION_MS = 260;
    private static final float DEGREES_TO_RADIANS = (float) Math.PI / 180.0f;
    private static CaptureSession session;
    private static boolean portfolioMode;
    private static long lastModeToggleAt;
    private static final long MODE_SWITCH_COOLDOWN_MS = 400L;
    private static final double MIN_ZOOM = 0.5;
    private static final double MAX_ZOOM = 2.5;
    private static final double ZOOM_STEP = 0.1;
    private static final Set<UUID> PENDING_REVEALS = new HashSet<>();
    private static final Map<UUID, Long> AWAITING_STORE = new HashMap<>();
    private static final Map<UUID, CameraPose> CAMERA_POSES = new HashMap<>();
    private static final Map<UUID, ArmAngles> CAMERA_ARM_ANGLES = new HashMap<>();
    /** Grace window after the pickup cutscene during which stray clicks may not open the viewfinder. */
    private static final long POST_CUTSCENE_OPEN_BLOCK_MS = 650L;
    private static long cameraOpenBlockedUntilMs;

    private PhotoClient() {}

    /** Blocks the viewfinder for the given time (e.g. right after a cutscene swallowed a click). */
    public static void blockCameraOpen(long millis) {
        cameraOpenBlockedUntilMs = Math.max(cameraOpenBlockedUntilMs, System.currentTimeMillis() + millis);
    }

    public static boolean isCameraOpenBlocked() {
        return System.currentTimeMillis() < cameraOpenBlockedUntilMs;
    }

    /** RMB opens the outward-body/inward-lens selfie viewfinder; Esc closes it. */
    public static void startCapture(Hand requestedHand) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;
        // Never let a click that was held/queued across the pickup cutscene open
        // the viewfinder the moment the cinematic releases the mouse.
        if (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive() || isCameraOpenBlocked()) return;
        if (session != null) {
            finishSession(session);
            return;
        }
        if (client.currentScreen != null) return;
        Hand hand = cameraHand(client, requestedHand);
        if (hand == null) {
            message(client, "Сначала возьмите фотоаппарат в руку.");
            return;
        }
        if (client.player.hasVehicle()) {
            message(client, "Выйдите из транспорта перед съёмкой.");
            return;
        }
        if (client.player.isUsingItem()) {
            if (client.player.getActiveItem().isOf(ModItems.CAMERA)) client.player.stopUsingItem();
            else {
                message(client, "Сначала закончите использование текущего предмета.");
                return;
            }
        }

        CaptureSession created = new CaptureSession(hand, client.options.getPerspective(),
                client.options.hudHidden, client.player);
        created.portfolioMode = portfolioMode;
        session = created;
        created.setup = computeCamera(client, created);
        activateCameraPose(client.player, hand);
        // Render the local world body and its own raised arm/camera in the same
        // world pass. The virtual lens stands in front and looks back at the group.
        client.options.setPerspective(Perspective.THIRD_PERSON_BACK);
        client.options.hudHidden = false;
        client.gameRenderer.setBlockOutlineEnabled(false);
        client.player.setCurrentHand(hand);
        client.player.swingHand(hand);
        pinPhotographer(client.player);
        client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_STONE_BUTTON_CLICK_ON, 0.8f, 1.2f));
        sendViewfinder(true);

    }

    private static boolean ownsAlbum(ClientPlayerEntity player) {
        if (player.getInventory().contains(new ItemStack(ModItems.ALBUM))) return true;
        var pockets = ((PocketInventoryAccess) player).polaroid$getPockets();
        for (int i = 0; i < pockets.size(); i++) {
            if (pockets.getStack(i).isOf(ModItems.ALBUM)) return true;
        }
        return false;
    }

    public static void openAlbum() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || !ownsAlbum(client.player)) return;
        // The screen deliberately does not consume B itself: this END_CLIENT_TICK
        // handler sees the still-open screen and closes it exactly once. Handling B
        // in both places used to close and immediately reopen the album in one tick.
        if (client.currentScreen instanceof AlbumScreen) {
            client.setScreen(null);
            return;
        }
        if (session != null) return;
        if (client.currentScreen != null) return;
        client.setScreen(new AlbumScreen(false, null));
        AlbumClient.requestSync();
    }

    /**
     * Cancels vanilla attack/use/hotbar handling while the viewfinder is active.
     * Mouse look is redirected to the lens and movement is pinned by the
     * ClientPlayerEntity mixin; other players remain fully live.
     */
    public static boolean handleInput(MinecraftClient client) {
        if (session == null) {
            if (client.player == null || client.currentScreen != null
                    || cameraHand(client, client.player, null) == null) return false;
            boolean cameraClick = false;
            while (client.options.attackKey.wasPressed()) cameraClick = true;
            return cameraClick;
        }
        while (client.options.attackKey.wasPressed()) shutter();
        while (client.options.jumpKey.wasPressed()) togglePhotoMode();
        adjustHand(client, client.options.forwardKey, 0.0f, -0.10f);
        adjustHand(client, client.options.backKey, 0.0f, 0.10f);
        adjustHand(client, client.options.leftKey, 0.10f, 0.0f);
        adjustHand(client, client.options.rightKey, -0.10f, 0.0f);
        drain(client.options.pickItemKey);
        drain(client.options.togglePerspectiveKey);
        drain(client.options.smoothCameraKey);
        drain(client.options.advancementsKey);
        drain(client.options.swapHandsKey);
        drain(client.options.dropKey);
        drain(client.options.socialInteractionsKey);
        drain(client.options.screenshotKey);
        drain(client.options.fullscreenKey);
        drain(client.options.spectatorOutlinesKey);
        drain(client.options.playerListKey);
        for (KeyBinding key : client.options.hotbarKeys) drain(key);
        // Let vanilla refresh held-key states (especially sneak) while our tick/mixin
        // still pins horizontal movement. Cancelling all input here caused sticky crouch.
        return false;
    }

    /** Mouse wheel zoom for the active viewfinder; one notch moves by 0.1x. */
    public static boolean adjustZoom(double scrollAmount) {
        CaptureSession current = session;
        if (current == null || scrollAmount == 0.0) return false;
        double direction = Math.signum(scrollAmount);
        current.zoom = MathHelper.clamp(current.zoom + direction * ZOOM_STEP, MIN_ZOOM, MAX_ZOOM);
        return true;
    }

    public static double zoomLevel() {
        return session == null ? 1.0 : session.zoom;
    }

    private static void togglePhotoMode() {
        long now = System.currentTimeMillis();
        if (now - lastModeToggleAt < MODE_SWITCH_COOLDOWN_MS) return;
        lastModeToggleAt = now;
        portfolioMode = !portfolioMode;
        CaptureSession current = session;
        if (current != null) current.portfolioMode = portfolioMode;
    }

    private static void adjustHand(MinecraftClient client, KeyBinding key, float yawDelta, float pitchDelta) {
        CaptureSession current = session;
        if (current == null) return;
        while (key.wasPressed()) {
            current.armYawOffset = MathHelper.clamp(current.armYawOffset + yawDelta, -0.75f, 0.75f);
            current.armPitchOffset = MathHelper.clamp(current.armPitchOffset + pitchDelta, -0.65f, 0.65f);
        }
    }

    private static void drain(KeyBinding key) {
        while (key.wasPressed()) {
            // Consume the press so it does not fire after leaving the viewfinder.
        }
    }

    /** Left mouse button: ask the server for permission, then capture the next world frame. */
    public static void shutter() {
        MinecraftClient client = MinecraftClient.getInstance();
        CaptureSession current = session;
        if (current == null || current.shutterPending || client.player == null || client.currentScreen != null
                || client.player.getItemCooldownManager().isCoolingDown(ModItems.CAMERA)) return;
        if (cameraHand(client, current.hand) == null) {
            cancel("Фотоаппарат больше не в руке.");
            return;
        }
        if (current.portfolioMode && !AlbumClient.isPortfolioUnlocked()) {
            CapturePresentationClient.showStatus("Портфолио пока заблокировано", 0xFFD4D0C8);
            return;
        }
        current.id = UUID.randomUUID();
        current.shutterPending = true;
        current.shutterSentAt = System.currentTimeMillis();
        if (current.setup == null) current.setup = computeCamera(client, current);
        current.shutterSetup = current.setup;
        NbtCompound data = new NbtCompound();
        data.putUuid("id", current.id);
        data.putBoolean("portfolio", current.portfolioMode);
        data.putDouble("cameraX", current.setup.pos.x);
        data.putDouble("cameraY", current.setup.pos.y);
        data.putDouble("cameraZ", current.setup.pos.z);
        data.putDouble("cameraYaw", current.setup.yaw);
        data.putDouble("cameraPitch", current.setup.pitch);
        data.putDouble("fov", applyZoomToFov(Math.max(115.0, client.options.getFov().getValue())));
        data.putDouble("aspect", client.getWindow().getFramebufferWidth()
                / (double) Math.max(1, client.getWindow().getFramebufferHeight()));
        ClientPlayNetworking.send(PolaroidPackets.c2s("capture", data));
        client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_STONE_BUTTON_CLICK_ON, 0.9f, 1.5f));
    }

    public static void tick(MinecraftClient client) {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Long>> iterator = AWAITING_STORE.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Long> entry = iterator.next();
            if (now - entry.getValue() > 15000) {
                iterator.remove();
                message(client, "Хост не подтвердил сохранение фото. Проверьте, что мод установлен на обоих клиентах.");
            }
        }

        tickCameraPoses(client, now);
        CaptureSession current = session;
        if (current == null) return;
        if (client.player == null || client.world == null) {
            cancel("Съёмка отменена: мир изменился.");
            return;
        }
        if (cameraHand(client, current.hand) == null) {
            cancel("Съёмка отменена: фотоаппарат больше не в руке.");
            return;
        }
        // Some screen/input paths (notably chat) update the vanilla perspective.
        // Keep the camera's third-person world pass pinned until the session ends.
        if (client.options.getPerspective() != Perspective.THIRD_PERSON_BACK) {
            client.options.setPerspective(Perspective.THIRD_PERSON_BACK);
        }

        if (!client.player.isUsingItem() || !client.player.getActiveItem().isOf(ModItems.CAMERA)) {
            client.player.setCurrentHand(current.hand);
        }
        current.setup = current.shutterPending && current.shutterSetup != null
                ? current.shutterSetup : computeCamera(client, current);
        pinPhotographer(client.player);
        if (current.shutterPending && !current.chunksSent && now - current.shutterSentAt > ACCEPT_TIMEOUT_MS) {
            cancel("Хост не подтвердил съёмку. Проверьте подключение и попробуйте ещё раз.");
        }
    }

    public static double applyZoomToFov(double baseFov) {
        CaptureSession current = session;
        if (current == null || Math.abs(current.zoom - 1.0) < 0.0001) return baseFov;
        double halfAngle = Math.toRadians(baseFov) * 0.5;
        return Math.toDegrees(2.0 * Math.atan(Math.tan(halfAngle) / current.zoom));
    }

    public static void applyCamera(PolaroidCamera camera) {
        CaptureSession current = session;
        // Keep the selected selfie-lens perspective while GUI screens are open too;
        // inventory must not flip the camera back to the player's normal viewpoint.
        // Keep the external lens camera active across inventory/chat screens too.
        // HandledScreenMixin removes only the blur layer and PhotoClient.renderOverlay
        // hides its dark masks while a screen is open, so the live camera world remains
        // visible without switching to vanilla third-person.
        if (current != null && current.setup != null) {
            camera.polaroid$setGroupCamera(current.setup.pos, current.setup.yaw, current.setup.pitch);
        }
    }

    /** Receives the transformed lens-face center from the actual held-item render matrix. */
    public static void captureHeldCameraLens(Vec3d worldPosition) {
        CaptureSession current = session;
        if (current == null || worldPosition == null) return;
        current.heldLensPosition = worldPosition;
        current.heldLensUpdatedAt = System.currentTimeMillis();
    }

    /** Redirects the already sensitivity-adjusted vanilla mouse delta to the lens. */
    public static boolean rotateCamera(ClientPlayerEntity player, double cursorDeltaX, double cursorDeltaY) {
        MinecraftClient client = MinecraftClient.getInstance();
        CaptureSession current = session;
        if (current == null || player != client.player) return false;
        if (current.shutterPending) return true; // The accepted PNG keeps the exact requested pose.
        current.cameraYawOffset = MathHelper.clamp(
                current.cameraYawOffset + (float) cursorDeltaX * 0.15f,
                -MAX_SELFIE_YAW_OFFSET, MAX_SELFIE_YAW_OFFSET);
        current.cameraPitchOffset = MathHelper.clamp(
                current.cameraPitchOffset + (float) cursorDeltaY * 0.15f,
                MIN_SELFIE_PITCH_OFFSET, MAX_SELFIE_PITCH_OFFSET);
        current.setup = computeCamera(client, current);
        return true;
    }

    /** Zeroes fresh keyboard input before vanilla applies movement. */
    public static void freezePhotographer(ClientPlayerEntity player) {
        MinecraftClient client = MinecraftClient.getInstance();
        CaptureSession current = session;
        if (current == null || player != client.player) return;
        if (player.input != null) {
            player.input.movementSideways = 0.0f;
            player.input.movementForward = 0.0f;
            player.input.pressingForward = false;
            player.input.pressingBack = false;
            player.input.pressingLeft = false;
            player.input.pressingRight = false;
            player.input.jumping = false;
            player.input.sneaking = current.sneakingAtStart;
        }
        player.sidewaysSpeed = 0.0f;
        player.forwardSpeed = 0.0f;
        player.setSprinting(false);
        player.setSneaking(current.sneakingAtStart);
    }

    /** Pins the authoritative client position before movement packets are sent. */
    public static void pinPhotographer(ClientPlayerEntity player) {
        MinecraftClient client = MinecraftClient.getInstance();
        CaptureSession current = session;
        if (current == null || player != client.player) return;
        freezePhotographer(player);
        player.setPosition(current.anchorPos);
        player.setVelocity(Vec3d.ZERO);
        player.setYaw(current.anchorYaw);
        Vec3d eye = current.anchorPos.add(0.0, current.eyeHeight, 0.0);
        Vec3d lens = current.setup == null ? eye.add(0.0, 0.0, 1.0) : current.setup.pos;
        Vec3d towardLens = lens.subtract(eye).normalize();
        float aimedYaw = (float) Math.toDegrees(Math.atan2(-towardLens.x, towardLens.z));
        float aimedPitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(towardLens.y, -1.0, 1.0)));
        aimedPitch = MathHelper.clamp(aimedPitch, -85.0f, 85.0f);
        player.setPitch(aimedPitch);
        player.setBodyYaw(current.anchorBodyYaw);
        player.setHeadYaw(aimedYaw);
        player.prevX = current.anchorPos.x;
        player.prevY = current.anchorPos.y;
        player.prevZ = current.anchorPos.z;
        player.prevYaw = current.anchorYaw;
        player.prevPitch = aimedPitch;
        player.prevBodyYaw = current.anchorBodyYaw;
        player.prevHeadYaw = aimedYaw;
    }

    /** Captures the already-rendered game frame once; there is no second world pass. */
    public static void afterWorldRender(MinecraftClient client) {
        CaptureSession current = session;
        if (current == null) return;
        long now = System.currentTimeMillis();
        boolean sendPreview = now - current.lastPreviewSentAt >= PreviewFrame.MIN_INTERVAL_MS;
        if (!sendPreview && !current.captureRequested) return;
        try (NativeImage full = ScreenshotRecorder.takeScreenshot(client.getFramebuffer())) {
            if (sendPreview && !current.captureRequested) {
                try {
                    sendPreviewFrame(client, current, full, now);
                } catch (RuntimeException exception) {
                    PolaroidStoryMod.LOGGER.warn("Could not send live preview: {}", exception.toString());
                }
            }
            if (current.captureRequested) {
                current.captureRequested = false;
                captureFrame(client, current, full);
            }
        } catch (OutOfMemoryError error) {
            current.captureRequested = false;
            PolaroidStoryMod.LOGGER.error("Insufficient memory while capturing Polaroid frame", error);
            CapturePresentationClient.showStatus("Не удалось сделать снимок", 0xFFFF6B5E);
            cancel("Снимок отменён.");
        } catch (Exception exception) {
            PolaroidStoryMod.LOGGER.error("Could not read Polaroid frame", exception);
            cancel("Не удалось захватить кадр: " + exception.getMessage());
        }
    }

    /** Sends the same framebuffer crop as the final PNG, reduced to bounded raw pixels. */
    private static void sendPreviewFrame(MinecraftClient client, CaptureSession current,
                                         NativeImage full, long now) {
        Crop crop = cropFor(full.getWidth(), full.getHeight());
        try (NativeImage small = new NativeImage(PreviewFrame.WIDTH, PreviewFrame.HEIGHT, false)) {
            full.resizeSubRectTo(crop.x, crop.y, crop.width, crop.height, small);
            byte[] frame = PreviewFrame.packPixels(small.copyPixelsRgba());
            long sequence = ++current.previewSequence;
            byte[][] chunks = PreviewFrame.split(frame);
            for (int index = 0; index < chunks.length; index++) {
                NbtCompound data = new NbtCompound();
                data.putLong("sequence", sequence);
                data.putInt("index", index);
                data.putInt("total", chunks.length);
                data.putByteArray("bytes", chunks[index]);
                ClientPlayNetworking.send(PolaroidPackets.c2s("preview", data));
            }
            current.lastPreviewSentAt = now;
        }
    }

    private static void captureFrame(MinecraftClient client, CaptureSession current, NativeImage full) {
        try {
            Crop crop = cropFor(full.getWidth(), full.getHeight());
            byte[] png;
            NativeImage small = new NativeImage(PhotoPng.WIDTH, PhotoPng.HEIGHT, false);
            boolean imageTransferred = false;
            try {
                full.resizeSubRectTo(crop.x, crop.y, crop.width, crop.height, small);
                png = small.getBytes();
                // Drop full-resolution native framebuffer before building the texture.
                full.close();
                PhotoPng.validate(png);
                imageTransferred = true;
                CapturePresentationClient.showCapturedPhoto(small);
            } finally {
                if (!imageTransferred) small.close();
            }
            if (png.length > AlbumServer.MAX_IMAGE_BYTES) {
                throw new IllegalStateException("Unexpected PNG size: " + png.length);
            }
            int total = (png.length + AlbumServer.CHUNK_SIZE - 1) / AlbumServer.CHUNK_SIZE;
            for (int index = 0; index < total; index++) {
                int start = index * AlbumServer.CHUNK_SIZE;
                int length = Math.min(AlbumServer.CHUNK_SIZE, png.length - start);
                byte[] chunk = new byte[length];
                System.arraycopy(png, start, chunk, 0, length);
                NbtCompound data = new NbtCompound();
                data.putUuid("id", current.id);
                data.putInt("index", index);
                data.putInt("total", total);
                data.putByteArray("bytes", chunk);
                ClientPlayNetworking.send(PolaroidPackets.c2s("chunk", data));
            }
            current.chunksSent = true;
            AWAITING_STORE.put(current.id, System.currentTimeMillis());
            finishSession(current);
            client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.BLOCK_DISPENSER_LAUNCH, 0.7f, 1.4f));
        } catch (Exception exception) {
            PolaroidStoryMod.LOGGER.error("Could not capture Polaroid frame", exception);
            cancel("Не удалось захватить кадр: " + exception.getMessage());
        }
    }

    /** Draws the live 4:3 viewfinder. The capture uses the same crop rectangle. */
    public static void renderOverlay(DrawContext context) {
        CaptureSession current = session;
        if (current == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        // The viewfinder's dark masks/border are part of the HUD framebuffer. If
        // drawn while a handled screen is opening, they obscure the live world
        // under the inventory. Keep the lens/session running, but omit HUD chrome.
        if (client.currentScreen != null) return;
        int width = client.getWindow().getScaledWidth();
        int height = client.getWindow().getScaledHeight();
        Crop frame = cropFor(width, height);
        int right = frame.x + frame.width;
        int bottom = frame.y + frame.height;

        context.fill(0, 0, width, frame.y, 0x66000000);
        context.fill(0, bottom, width, height, 0x66000000);
        context.fill(0, frame.y, frame.x, bottom, 0x66000000);
        context.fill(right, frame.y, width, bottom, 0x66000000);
        drawDashedRect(context, frame.x, frame.y, right, bottom, 4, 0xFF101010);
        drawDashedRect(context, frame.x, frame.y, right, bottom, 2, 0xFFF7F7F7);
        drawZoomScale(context, frame);

        int titleY = frame.y >= 22 ? frame.y - 18 : frame.y + 6;
        context.drawCenteredTextWithShadow(client.textRenderer,
                "ЛКМ — фото   •   Пробел — режим   •   Esc — выйти", width / 2, titleY, 0xFFFFFFFF);
        int chipH = 16;
        int storyW = Math.min(66, Math.max(48, width / 7));
        int portfolioW = Math.min(118, Math.max(86, width / 3));
        int gap = 4;
        int controlsWidth = storyW + gap + portfolioW;
        if (controlsWidth > width - 12) {
            float scale = (float) (width - 12) / controlsWidth;
            storyW = Math.max(40, (int) (storyW * scale));
            portfolioW = Math.max(70, width - 12 - storyW - gap);
            controlsWidth = storyW + gap + portfolioW;
        }
        int sideWidth = width - right - 12;
        boolean useSideRail = sideWidth >= 92;
        boolean sideBySide = useSideRail && sideWidth >= controlsWidth;
        if (useSideRail && !sideBySide) {
            storyW = Math.min(storyW, sideWidth - 8);
            portfolioW = Math.min(portfolioW, sideWidth - 8);
            controlsWidth = Math.max(storyW, portfolioW);
        }
        int controlsX = useSideRail ? right + 12 : Math.max(6, right - controlsWidth);
        int controlsY = useSideRail
                ? frame.y + (frame.height - (chipH * 2 + 42)) / 2
                : Math.min(height - chipH * 2 - 8, bottom + 4);
        if (sideBySide) {
            drawModeChip(context, controlsX, controlsY, storyW, chipH, "СЮЖЕТ", !current.portfolioMode, false);
            drawModeChip(context, controlsX + storyW + gap, controlsY, portfolioW, chipH,
                    "ПОРТФОЛИО", current.portfolioMode, !AlbumClient.isPortfolioUnlocked());
        } else {
            drawModeChip(context, controlsX, controlsY, storyW, chipH, "СЮЖЕТ", !current.portfolioMode, false);
            drawModeChip(context, controlsX, controlsY + chipH + 3, portfolioW, chipH,
                    "ПОРТФОЛИО", current.portfolioMode, !AlbumClient.isPortfolioUnlocked());
        }
        int hintX = controlsX;
        int hintWidth = sideBySide ? controlsWidth : Math.max(storyW, portfolioW);
        int hintY = sideBySide ? controlsY + chipH + 5 : controlsY + chipH * 2 + 8;
        context.drawCenteredTextWithShadow(client.textRenderer, "Пробел — режим",
                hintX + hintWidth / 2, hintY, 0xFFFFE5A1);
        if (sideBySide && controlsWidth > 150) {
            context.drawCenteredTextWithShadow(client.textRenderer,
                    current.shutterPending ? "Ожидание хоста…" : "WASD — рука • мышь — ракурс",
                    hintX + hintWidth / 2, hintY + 12,
                    current.shutterPending ? 0xFFFFD47A : 0xFFFFFFFF);
        }
    }

    private static void drawZoomScale(DrawContext context, Crop frame) {
        MinecraftClient client = MinecraftClient.getInstance();
        int railWidth = 58;
        int railHeight = Math.min(242, Math.max(188, frame.height / 2));
        railHeight = Math.min(railHeight, client.getWindow().getScaledHeight() - 16);
        int x = Math.max(4, frame.x - railWidth - 12);
        int y = Math.max(8, Math.min(client.getWindow().getScaledHeight() - railHeight - 8,
                frame.y + (frame.height - railHeight) / 2));
        context.fill(x + 3, y + 4, x + railWidth + 3, y + railHeight + 4, 0x50000000);
        context.fill(x, y, x + railWidth, y + railHeight, 0xDD201915);
        context.fill(x + 2, y + 2, x + railWidth - 2, y + railHeight - 2, 0xFF493529);
        context.fill(x + 4, y + 4, x + railWidth - 4, y + railHeight - 4, 0xFF30251F);
        context.drawCenteredTextWithShadow(client.textRenderer, "ZOOM", x + railWidth / 2, y + 7, 0xFFFFE5A1);
        String current = String.format(java.util.Locale.ROOT, "%.1fx", zoomLevel());
        context.drawCenteredTextWithShadow(client.textRenderer, current, x + railWidth / 2, y + 19, 0xFFFFD47A);
        int trackTop = y + 42;
        int trackBottom = y + railHeight - 18;
        int trackX = x + railWidth - 13;
        context.fill(trackX - 1, trackTop, trackX + 1, trackBottom + 1, 0xFF8B7964);
        // Short 0.1x subdivisions; 0.5x stations receive the long marks requested.
        for (int i = 0; i <= 20; i++) {
            double value = 0.5 + i * 0.1;
            int markY = trackBottom - (int) Math.round((value - 0.5) / 2.0 * (trackBottom - trackTop));
            boolean major = i % 5 == 0;
            int length = major ? 13 : 5;
            int color = value <= zoomLevel() + 0.001 ? 0xFFFFD47A : 0xFF9D8B74;
            context.fill(trackX - length, markY, trackX, markY + (major ? 2 : 1), color);
            if (major) {
                String label = String.format(java.util.Locale.ROOT, "%.1fx", value);
                int labelWidth = client.textRenderer.getWidth(label);
                context.drawTextWithShadow(client.textRenderer, label,
                        trackX - length - labelWidth - 3, markY - 4, 0xFFFFF7E8);
            }
        }
        // Flat slider bar only: deliberately no round knob/circle on the zoom rail.
        int cursorY = trackBottom - (int) Math.round((zoomLevel() - 0.5) / 2.0 * (trackBottom - trackTop));
        context.fill(x + 7, cursorY - 2, trackX + 1, cursorY + 2, 0xFF201915);
        context.fill(x + 8, cursorY - 1, trackX, cursorY + 1, 0xFFFFE5A1);
    }

    private static void drawModeChip(DrawContext context, int x, int y, int width, int height,
                                     String label, boolean selected, boolean locked) {
        int border = selected && locked ? 0xFFC69A53 : selected ? 0xFF132921 : 0xFF504B45;
        int fill = locked ? 0xFF77736E : selected ? 0xFF47786C : 0xFF8D8982;
        context.fill(x + 1, y + 2, x + width + 1, y + height + 2, 0x70000000);
        context.fill(x, y, x + width, y + height, border);
        context.fill(x + 1, y + 1, x + width - 1, y + height - 1, fill);
        if (!locked) {
            context.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer,
                    label, x + width / 2, y + 4, 0xFFFFF7E8);
        } else {
            int lockX = x + 5;
            context.fill(lockX + 2, y + 3, lockX + 8, y + 8, 0xFFD4D0C8);
            context.fill(lockX + 3, y + 5, lockX + 7, y + 8, fill);
            context.fill(lockX + 1, y + 7, lockX + 9, y + 13, 0xFFD4D0C8);
            MinecraftClient client = MinecraftClient.getInstance();
            String fitted = client.textRenderer.trimToWidth(label, Math.max(0, width - 20));
            context.drawText(client.textRenderer, fitted, lockX + 13, y + 4, 0xFFD4D0C8, false);
        }
    }

    private static void drawDashedRect(DrawContext context, int x1, int y1, int x2, int y2, int thickness, int color) {
        dashedLine(context, x1, y1, x2, y1, thickness, color);
        dashedLine(context, x1, y2, x2, y2, thickness, color);
        dashedLine(context, x1, y1, x1, y2, thickness, color);
        dashedLine(context, x2, y1, x2, y2, thickness, color);
    }

    private static void dashedLine(DrawContext context, int x1, int y1, int x2, int y2, int thickness, int color) {
        boolean horizontal = y1 == y2;
        int length = horizontal ? x2 - x1 : y2 - y1;
        for (int offset = 0; offset < length; offset += 14) {
            int end = Math.min(length, offset + 8);
            if (horizontal) context.fill(x1 + offset, y1, x1 + end, y1 + thickness, color);
            else context.fill(x1, y1 + offset, x1 + thickness, y1 + end, color);
        }
    }

    private static Crop cropFor(int width, int height) {
        int maxWidth = width;
        int maxHeight = width * 3 / 4;
        if (maxHeight > height) {
            maxHeight = height;
            maxWidth = height * 4 / 3;
        }
        int cropWidth = Math.max(16, maxWidth * 84 / 100);
        int cropHeight = cropWidth * 3 / 4;
        int limitedHeight = Math.max(12, maxHeight * 84 / 100);
        if (cropHeight > limitedHeight) {
            cropHeight = limitedHeight;
            cropWidth = cropHeight * 4 / 3;
        }
        return new Crop((width - cropWidth) / 2, (height - cropHeight) / 2, cropWidth, cropHeight);
    }

    public static void receivePose(NbtCompound data) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) return;
        UUID uuid = data.getUuid("player");
        // The local session owns its own pose; a late server broadcast must not reopen it.
        if (client.player != null && client.player.getUuid().equals(uuid)) return;
        boolean active = data.getBoolean("active");
        for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
            if (!player.getUuid().equals(uuid)) continue;
            if (active) {
                Hand hand = cameraHand(client, player, null);
                if (hand != null) {
                    activateCameraPose(player, hand);
                    if (!player.isUsingItem() || !player.getActiveItem().isOf(ModItems.CAMERA)) {
                        player.setCurrentHand(hand);
                    }
                    player.swingHand(hand);
                } else {
                    deactivateCameraPose(uuid);
                }
            } else {
                deactivateCameraPose(uuid);
                if (player.isUsingItem() && player.getActiveItem().isOf(ModItems.CAMERA)) {
                    player.stopUsingItem();
                }
            }
        }
    }

    /** Returns the hand whose player model should use the custom camera pose. */
    public static Hand cameraPoseHand(AbstractClientPlayerEntity player) {
        CameraPose pose = CAMERA_POSES.get(player.getUuid());
        if (pose == null || !player.getStackInHand(pose.hand).isOf(ModItems.CAMERA)) return null;
        return pose.hand;
    }

    /** Smooth 0..1 transition used by the player model for both raising and lowering. */
    public static float cameraPoseProgress(AbstractClientPlayerEntity player) {
        CameraPose pose = CAMERA_POSES.get(player.getUuid());
        if (pose == null) return 0.0f;
        float linear = MathHelper.clamp(
                (System.currentTimeMillis() - pose.changedAt) / (float) POSE_TRANSITION_MS, 0.0f, 1.0f);
        float eased = linear * linear * (3.0f - 2.0f * linear);
        return pose.active ? eased : 1.0f - eased;
    }

    /** Head angles in radians, relative to the body, looking at the physical held camera. */
    public static CameraLook cameraLook(AbstractClientPlayerEntity player) {
        CameraPose pose = CAMERA_POSES.get(player.getUuid());
        if (pose == null || !player.getStackInHand(pose.hand).isOf(ModItems.CAMERA)) return null;

        float bodyYawRadians = player.getBodyYaw() * DEGREES_TO_RADIANS;
        Vec3d forward = new Vec3d(-MathHelper.sin(bodyYawRadians), 0, MathHelper.cos(bodyYawRadians));
        Vec3d right = new Vec3d(-forward.z, 0, forward.x);
        double side = isRightHand(player, pose.hand) ? 0.44 : -0.44;
        Vec3d eye = player.getEyePos();
        Vec3d target = eye.add(forward.multiply(0.72)).add(right.multiply(side));
        CaptureSession active = session;
        if (active != null && player == MinecraftClient.getInstance().player
                && active.heldLensPosition != null
                && System.currentTimeMillis() - active.heldLensUpdatedAt < 500L) {
            target = active.heldLensPosition;
        }
        Vec3d look = target.subtract(eye).normalize();
        float worldYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float relativeYaw = MathHelper.wrapDegrees(worldYaw - player.getBodyYaw());
        float pitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(look.y, -1.0, 1.0)));
        return new CameraLook(
                MathHelper.clamp(relativeYaw * DEGREES_TO_RADIANS, -75.0f * DEGREES_TO_RADIANS, 75.0f * DEGREES_TO_RADIANS),
                MathHelper.clamp(pitch * DEGREES_TO_RADIANS, -65.0f * DEGREES_TO_RADIANS, 65.0f * DEGREES_TO_RADIANS));
    }

    private static boolean isRightHand(AbstractClientPlayerEntity player, Hand hand) {
        return hand == Hand.MAIN_HAND
                ? player.getMainArm() == Arm.RIGHT
                : player.getMainArm() != Arm.RIGHT;
    }

    /**
     * Blends vanilla arm angles into the extended-camera pose and records the
     * exact result for the held-item renderer in the same frame.
     */
    public static ArmAngles poseArmAngles(AbstractClientPlayerEntity player, Hand hand, Arm arm,
                                          float vanillaPitch, float vanillaYaw, float vanillaRoll) {
        float progress = cameraPoseProgress(player);
        boolean right = arm == Arm.RIGHT;
        CaptureSession current = session;
        float handPitchOffset = current != null && player == MinecraftClient.getInstance().player
                ? current.armPitchOffset : 0.0f;
        float handYawOffset = current != null && player == MinecraftClient.getInstance().player
                ? current.armYawOffset : 0.0f;
        // Camera stays at its default forward pose; only WASD moves this arm.
        float targetPitch = MathHelper.clamp(-1.45f + handPitchOffset, -2.05f, -0.85f);
        float pitch = MathHelper.lerp(progress, vanillaPitch, targetPitch);
        float targetYaw = (right ? 0.42f : -0.42f) + handYawOffset;
        float yaw = MathHelper.lerp(progress, vanillaYaw, targetYaw);
        float roll = MathHelper.lerp(progress, vanillaRoll, 0.0f);
        ArmAngles angles = new ArmAngles(arm, pitch, yaw, roll);
        CAMERA_ARM_ANGLES.put(player.getUuid(), angles);
        return angles;
    }

    public static ArmAngles cameraArmAngles(AbstractClientPlayerEntity player, Arm arm) {
        if (cameraPoseHand(player) == null) return null;
        ArmAngles angles = CAMERA_ARM_ANGLES.get(player.getUuid());
        return angles != null && angles.arm == arm ? angles : null;
    }

    public static void clearCameraArmAngles(AbstractClientPlayerEntity player) {
        CAMERA_ARM_ANGLES.remove(player.getUuid());
    }

    private static void activateCameraPose(AbstractClientPlayerEntity player, Hand hand) {
        UUID uuid = player.getUuid();
        CameraPose existing = CAMERA_POSES.get(uuid);
        if (existing != null && existing.active && existing.hand == hand) return;
        CAMERA_POSES.put(uuid, new CameraPose(hand, true, System.currentTimeMillis()));
    }

    private static void deactivateCameraPose(UUID uuid) {
        CameraPose existing = CAMERA_POSES.get(uuid);
        if (existing != null && existing.active) {
            CAMERA_POSES.put(uuid, new CameraPose(existing.hand, false, System.currentTimeMillis()));
        }
    }

    private static void tickCameraPoses(MinecraftClient client, long now) {
        if (client.world == null) {
            CAMERA_POSES.clear();
            CAMERA_ARM_ANGLES.clear();
            return;
        }
        for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
            CameraPose pose = CAMERA_POSES.get(player.getUuid());
            if (pose != null && pose.active && !player.getStackInHand(pose.hand).isOf(ModItems.CAMERA)) {
                deactivateCameraPose(player.getUuid());
            }
        }
        Iterator<Map.Entry<UUID, CameraPose>> iterator = CAMERA_POSES.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, CameraPose> entry = iterator.next();
            CameraPose pose = entry.getValue();
            if (!pose.active && now - pose.changedAt > POSE_TRANSITION_MS + 80) {
                CAMERA_ARM_ANGLES.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    public record CameraLook(float yaw, float pitch) {}
    public record ArmAngles(Arm arm, float pitch, float yaw, float roll) {}

    public static void revealToClient(UUID id) {
        if (id == null) return;
        Identifier texture = AlbumClient.texture(id);
        if (texture != null) {
            CapturePresentationClient.showExistingPhoto(texture);
        } else {
            PENDING_REVEALS.add(id);
            AlbumClient.ensureImage(id);
        }
    }

    public static void imageInstalled(UUID id) {
        if (id == null || !PENDING_REVEALS.remove(id)) return;
        Identifier texture = AlbumClient.texture(id);
        if (texture != null) CapturePresentationClient.showExistingPhoto(texture);
    }

    public static void accepted(UUID id) {
        if (SleepCutsceneClient.onAccepted(id)) return;
        CaptureSession current = session;
        if (current != null && current.shutterPending && current.id != null && current.id.equals(id)) {
            current.captureRequested = true;
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player != null) client.player.getItemCooldownManager().set(ModItems.CAMERA, 800);
        }
    }

    public static void rejected(UUID id, String reason) {
        if (SleepCutsceneClient.onRejected(id)) {
            message(MinecraftClient.getInstance(), reason);
            return;
        }
        if (id != null) AWAITING_STORE.remove(id);
        MinecraftClient client = MinecraftClient.getInstance();
        CaptureSession current = session;
        if (current != null && (id == null || current.id == null || current.id.equals(id))) finishSession(current);
        message(client, reason);
    }

    public static void stored(NbtCompound data) {
        UUID id = data.getUuid("id");
        AWAITING_STORE.remove(id);
        MinecraftClient client = MinecraftClient.getInstance();
        AlbumClient.ensureImage(id);
        client.getSoundManager().play(PositionedSoundInstance.master(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f));
        if (data.getBoolean("portfolio")) {
            message(client, "Личное фото сохранено в портфолио.");
        } else if (data.getBoolean("sleep")) {
            message(client, "Снимок «Тихая ночь» сохранён в редкой карточке.");
        } else {
            message(client, "Сюжетный кадр сохранён.");
        }
        if (client.currentScreen instanceof AlbumScreen screen) screen.photosChanged();
    }

    public static boolean isViewfinderActive() {
        return session != null;
    }

    public static void clear() {
        CaptureSession current = session;
        if (current != null) finishSession(current, false);
        AWAITING_STORE.clear();
        PENDING_REVEALS.clear();
        CAMERA_POSES.clear();
        CAMERA_ARM_ANGLES.clear();
        cameraOpenBlockedUntilMs = 0L;
    }

    /** Handles Escape before vanilla opens the pause menu. */
    public static boolean closeOnEscape(MinecraftClient client) {
        CaptureSession current = session;
        if (current == null) return false;
        finishSession(current);
        return true;
    }

    private static void cancel(String reason) {
        CaptureSession current = session;
        if (current != null) finishSession(current);
        message(MinecraftClient.getInstance(), reason);
    }

    private static void finishSession(CaptureSession current) {
        finishSession(current, true);
    }

    private static void finishSession(CaptureSession current, boolean notifyServer) {
        if (session != current) return;
        session = null;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            deactivateCameraPose(client.player.getUuid());
            boolean sneakHeld = client.options.sneakKey.isPressed();
            client.player.setSneaking(sneakHeld);
            if (client.player.input != null) client.player.input.sneaking = sneakHeld;
        }
        if (notifyServer) {
            if (current.shutterPending && !current.chunksSent && current.id != null) {
                NbtCompound data = new NbtCompound();
                data.putUuid("id", current.id);
                if (client.getNetworkHandler() != null) {
                    ClientPlayNetworking.send(PolaroidPackets.c2s("cancel", data));
                }
            }
            sendViewfinder(false);
        }
        client.options.setPerspective(current.previousPerspective);
        client.options.hudHidden = current.previousHudHidden;
        client.gameRenderer.setBlockOutlineEnabled(true);
        if (client.player != null && client.player.isUsingItem() && client.player.getActiveItem().isOf(ModItems.CAMERA)) {
            client.player.stopUsingItem();
        }
    }

    private static void sendViewfinder(boolean active) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.getNetworkHandler() == null) return;
        NbtCompound data = new NbtCompound();
        data.putBoolean("active", active);
        ClientPlayNetworking.send(PolaroidPackets.c2s("view", data));
    }

    /**
     * Places the virtual lens in front of the pinned photographer and turns it
     * back toward the body. With a nearby friend, the default focus is their
     * midpoint; bounded mouse offsets let the photographer refine the composition.
     */
    private static CameraSetup computeCamera(MinecraftClient client, CaptureSession current) {
        ClientPlayerEntity player = client.player;
        float bodyYaw = current.anchorBodyYaw * DEGREES_TO_RADIANS;
        Vec3d bodyForward = new Vec3d(-MathHelper.sin(bodyYaw), 0, MathHelper.cos(bodyYaw));
        Vec3d bodyRight = new Vec3d(-bodyForward.z, 0, bodyForward.x);
        boolean rightHand = isRightHand(player, current.hand);
        double side = rightHand ? 0.3125 : -0.3125;
        Vec3d eye = current.anchorPos.add(0, current.eyeHeight, 0);
        Vec3d focus = current.anchorPos.add(0, Math.max(0.0, current.eyeHeight - 0.12), 0);
        Vec3d groupFocus = Vec3d.ZERO;
        int groupMembers = 0;
        for (AbstractClientPlayerEntity member : client.world.getPlayers()) {
            if (member.isSpectator() || member.isInvisible()) continue;
            if (member != player && !AlbumServer.isWithinGroupRadius(
                    player.getPos().squaredDistanceTo(member.getPos()))) continue;
            groupFocus = groupFocus.add(member.getEyePos());
            groupMembers++;
        }
        if (groupMembers > 1) focus = groupFocus.multiply(1.0 / groupMembers);

        boolean exactHeldLens = current.heldLensPosition != null
                && System.currentTimeMillis() - current.heldLensUpdatedAt < 500L;
        Vec3d desired = current.heldLensPosition;
        if (!exactHeldLens) {
            // Bootstrap only: the renderer supplies the actual lens-face position
            // as soon as the held camera has completed one world-render pass.
            float poseProgress = cameraPoseProgress(player);
            float armPitch = MathHelper.lerp(poseProgress, -0.35f, -1.45f);
            double armDown = CAMERA_ARM_LENGTH * Math.cos(armPitch);
            double armForward = -CAMERA_ARM_LENGTH * Math.sin(armPitch);
            Vec3d shoulder = current.anchorPos.add(0, current.eyeHeight - 0.28, 0)
                    .add(bodyRight.multiply(side));
            desired = shoulder.add(bodyForward.multiply(armForward - CAMERA_LENS_OFFSET))
                    .add(0, -armDown, 0);
            BlockHitResult hit = client.world.raycast(new RaycastContext(eye, desired,
                    RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, player));
            if (hit.getType() != HitResult.Type.MISS) {
                Vec3d boomDirection = desired.subtract(eye).normalize();
                desired = hit.getPos().subtract(boomDirection.multiply(0.08));
            }
        }

        Vec3d look = focus.squaredDistanceTo(desired) < 0.04
                ? bodyForward.multiply(-1.0) : focus.subtract(desired).normalize();
        float baseYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float basePitch = (float) -Math.toDegrees(Math.asin(MathHelper.clamp(look.y, -1.0, 1.0)));
        float yaw = MathHelper.wrapDegrees(baseYaw + current.cameraYawOffset);
        float pitch = MathHelper.clamp(basePitch + current.cameraPitchOffset, MIN_PITCH, MAX_PITCH);
        return new CameraSetup(desired, yaw, pitch);
    }

    private static AbstractClientPlayerEntity nearestFriend(MinecraftClient client, ClientPlayerEntity player) {
        AbstractClientPlayerEntity nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (AbstractClientPlayerEntity other : client.world.getPlayers()) {
            if (other == player || other.isSpectator() || other.isInvisible()) continue;
            double distance = player.getPos().squaredDistanceTo(other.getPos());
            if (!AlbumServer.isWithinGroupRadius(distance) || distance >= nearestDistance) continue;
            nearest = other;
            nearestDistance = distance;
        }
        return nearest;
    }

    private static Hand cameraHand(MinecraftClient client, Hand requested) {
        return cameraHand(client, client.player, requested);
    }

    private static Hand cameraHand(MinecraftClient client, AbstractClientPlayerEntity player, Hand requested) {
        if (player == null) return null;
        if (requested != null && player.getStackInHand(requested).isOf(ModItems.CAMERA)) return requested;
        if (player.getMainHandStack().isOf(ModItems.CAMERA)) return Hand.MAIN_HAND;
        if (player.getOffHandStack().isOf(ModItems.CAMERA)) return Hand.OFF_HAND;
        return null;
    }

    private static void message(MinecraftClient client, String text) {
        if (client.player != null) {
            CapturePresentationClient.showStatus(text, 0xFFFFF7E8);
        }
    }

    private static final class CameraSetup {
        private final Vec3d pos;
        private final float yaw;
        private final float pitch;
        private CameraSetup(Vec3d pos, float yaw, float pitch) {
            this.pos = pos;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    private static final class CaptureSession {
        private final Hand hand;
        private final Perspective previousPerspective;
        private final boolean previousHudHidden;
        private final Vec3d anchorPos;
        private final float anchorYaw;
        private final float anchorPitch;
        private final float anchorBodyYaw;
        private final float anchorHeadYaw;
        private final double eyeHeight;
        private final boolean sneakingAtStart;
        private float cameraYawOffset;
        private float cameraPitchOffset;
        private double zoom = 1.0;
        private float armYawOffset;
        private float armPitchOffset;
        private CameraSetup setup;
        private CameraSetup shutterSetup;
        private Vec3d heldLensPosition;
        private long heldLensUpdatedAt;
        private UUID id;
        private long shutterSentAt;
        private long lastPreviewSentAt;
        private long previewSequence;
        private boolean shutterPending;
        private boolean portfolioMode;
        private boolean captureRequested;
        private boolean chunksSent;

        private CaptureSession(Hand hand, Perspective previousPerspective,
                               boolean previousHudHidden, ClientPlayerEntity player) {
            this.hand = hand;
            this.previousPerspective = previousPerspective;
            this.previousHudHidden = previousHudHidden;
            this.anchorPos = player.getPos();
            this.anchorYaw = player.getYaw();
            this.anchorPitch = player.getPitch();
            this.anchorBodyYaw = player.getBodyYaw();
            this.anchorHeadYaw = player.getHeadYaw();
            this.sneakingAtStart = player.isSneaking();
            this.eyeHeight = player.getStandingEyeHeight() - (sneakingAtStart ? 0.35 : 0.0);
        }
    }

    private record Crop(int x, int y, int width, int height) {}

    private record CameraPose(Hand hand, boolean active, long changedAt) {}
}
