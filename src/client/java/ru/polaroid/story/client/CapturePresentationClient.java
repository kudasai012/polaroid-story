package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import ru.polaroid.story.PolaroidStoryMod;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.PocketInventoryAccess;
import net.minecraft.item.ItemStack;
import ru.polaroid.story.album.PhotoPng;


/** Shutter flash, full-screen instant-photo reveal, and the clickable album tab. */
public final class CapturePresentationClient {
    private static Identifier latestPhotoTexture;
    private static NativeImageBackedTexture latestPhoto;
    private static boolean ownsLatestTexture;
    private static long revealStartedAt;
    private static boolean revealing;
    private static String statusText;
    private static int statusColor = 0xFFFFF7E8;
    private static long statusUntil;

    private CapturePresentationClient() {}

    /** Takes ownership of the already-downsampled NativeImage; never decodes PNG on MemoryStack. */
    public static void showCapturedPhoto(NativeImage image) {
        MinecraftClient client = MinecraftClient.getInstance();
        NativeImageBackedTexture texture = null;
        try {
            texture = new NativeImageBackedTexture(image);
            texture.setFilter(true, false);
            Identifier id = client.getTextureManager().registerDynamicTexture("polaroid_latest_capture", texture);
            discardLatestOwnedTexture(client);
            latestPhoto = texture;
            latestPhotoTexture = id;
            ownsLatestTexture = true;
            beginReveal();
        } catch (RuntimeException exception) {
            if (texture != null) texture.close();
            else if (image != null) image.close();
            PolaroidStoryMod.LOGGER.warn("Could not show captured photo: {}", exception.toString());
        } catch (OutOfMemoryError error) {
            if (texture != null) texture.close();
            else if (image != null) image.close();
            throw error;
        }
    }

    /** Animates an album texture owned by AlbumClient without taking ownership. */
    public static void showExistingPhoto(Identifier textureId) {
        MinecraftClient client = MinecraftClient.getInstance();
        discardLatestOwnedTexture(client);
        latestPhoto = null;
        latestPhotoTexture = textureId;
        ownsLatestTexture = false;
        beginReveal();
    }

    private static void beginReveal() {
        revealing = true;
        revealStartedAt = System.currentTimeMillis();
    }

    private static void discardLatestOwnedTexture(MinecraftClient client) {
        if (ownsLatestTexture && latestPhotoTexture != null) {
            client.getTextureManager().destroyTexture(latestPhotoTexture);
        }
        ownsLatestTexture = false;
        latestPhoto = null;
        latestPhotoTexture = null;
    }

    public static void showStatus(String text, int color) {
        statusText = text;
        statusColor = color;
        statusUntil = System.currentTimeMillis() + 2_600L;
    }

    public static void render(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.currentScreen != null) return;
        if (!PhotoClient.isViewfinderActive() && !SleepCutsceneClient.isActive() && hasAlbumToken(client)) {
            drawAlbumTab(context, client);
        }
        if (!revealing || latestPhotoTexture == null) {
            drawStatus(context, client);
            return;
        }

        long elapsed = System.currentTimeMillis() - revealStartedAt;
        int width = client.getWindow().getScaledWidth();
        int height = client.getWindow().getScaledHeight();
        Rect tab = tabBounds(width, height);
        final long flashMs = 110;
        final long fullPhotoHoldMs = 1050;
        final long centerShrinkEndMs = 1650;
        final long animationEndMs = 2250;

        if (elapsed < flashMs) {
            float strength = 1.0f - (float) elapsed / flashMs;
            int alpha = Math.min(245, Math.max(0, (int) (strength * 245)));
            context.fill(0, 0, width, height, (alpha << 24) | 0x00FFFFFF);
            return;
        }
        if (elapsed >= animationEndMs) {
            revealing = false;
            drawStatus(context, client);
            return;
        }

        // First hold the full-screen photo, then pull it inward to the screen
        // center. Only after that does the small print travel sideways into
        // the album pocket beside the hotbar.
        int centerW = Math.max(tab.w + 8, Math.round(width * 0.58f));
        int centerH = Math.max(tab.h + 8, Math.round(height * 0.58f));
        int centerX = (width - centerW) / 2;
        int centerY = (height - centerH) / 2;
        int x, y, drawW, drawH;
        if (elapsed <= fullPhotoHoldMs) {
            x = 0; y = 0; drawW = width; drawH = height;
        } else if (elapsed < centerShrinkEndMs) {
            float shrink = ease((float) (elapsed - fullPhotoHoldMs)
                    / (centerShrinkEndMs - fullPhotoHoldMs));
            x = Math.round(lerp(0, centerX, shrink));
            y = Math.round(lerp(0, centerY, shrink));
            drawW = Math.round(lerp(width, centerW, shrink));
            drawH = Math.round(lerp(height, centerH, shrink));
        } else {
            float travel = ease((float) (elapsed - centerShrinkEndMs)
                    / (animationEndMs - centerShrinkEndMs));
            x = Math.round(lerp(centerX, tab.x, travel));
            y = Math.round(lerp(centerY, tab.y, travel));
            drawW = Math.round(lerp(centerW, tab.w, travel));
            drawH = Math.round(lerp(centerH, tab.h, travel));
        }
        // Keep the print's alternating black/white perforated edge throughout the reveal.
        drawImageFill(context, latestPhotoTexture, x, y, drawW, drawH);
        drawPhotoBorder(context, x, y, drawW, drawH);
    }

    private static void drawStatus(DrawContext context, MinecraftClient client) {
        if (statusText == null || System.currentTimeMillis() > statusUntil) return;
        int width = client.getWindow().getScaledWidth();
        int y = client.getWindow().getScaledHeight() - 67;
        int textWidth = client.textRenderer.getWidth(statusText);
        int x = (width - textWidth) / 2;
        context.fill(x - 8, y - 3, x + textWidth + 8, y + 13, 0xD0201915);
        context.fill(x - 8, y - 3, x + textWidth + 8, y - 1, statusColor);
        context.drawTextWithShadow(client.textRenderer, statusText, x, y, statusColor);
    }

    /** Keep the closed album visible above chat, inventory, and pause screens. */
    /** The album tab belongs to the in-world HUD only; never draw it over screens. */
    public static void renderScreenTab(DrawContext context) {
        // Intentionally empty: render() draws the tab only when no screen is open.
    }

    private static boolean hasAlbumToken(MinecraftClient client) {
        if (client == null || client.player == null) return false;
        if (client.player.getInventory().contains(new ItemStack(ModItems.ALBUM))) return true;
        var pockets = ((PocketInventoryAccess) client.player).polaroid$getPockets();
        for (int i = 0; i < pockets.size(); i++) {
            if (pockets.getStack(i).isOf(ModItems.ALBUM)) return true;
        }
        return false;
    }

    private static void drawAlbumTab(DrawContext context, MinecraftClient client) {
        int width = client.getWindow().getScaledWidth();
        int height = client.getWindow().getScaledHeight();
        Rect r = tabBounds(width, height);
        // Closed miniature book: rounded-looking stepped cover, visible spine,
        // gilt page block and an English shortcut badge.
        context.fill(r.x + 3, r.y + 4, r.x + r.w + 3, r.y + r.h + 4, 0x78000000);
        context.fill(r.x, r.y, r.x + r.w, r.y + r.h, 0xFF201915);
        context.fill(r.x + 2, r.y + 2, r.x + r.w - 2, r.y + r.h - 2, 0xFFC69A53);
        context.fill(r.x + 4, r.y + 4, r.x + r.w - 4, r.y + r.h - 4, 0xFF493529);
        context.fill(r.x + 7, r.y + 6, r.x + 12, r.y + r.h - 7, 0xFFB6533D);
        context.fill(r.x + 8, r.y + 8, r.x + 10, r.y + r.h - 9, 0xFFFFE5A1);
        context.fill(r.x + 15, r.y + 8, r.x + r.w - 8, r.y + r.h - 8, 0xFF47786C);
        context.fill(r.x + 17, r.y + 10, r.x + r.w - 10, r.y + r.h - 10, 0xFF3F6D62);
        // Stamped gold camera medallion on the front cover.
        int cx = r.x + r.w / 2;
        int cy = r.y + r.h / 2 - 2;
        context.fill(cx - 10, cy - 8, cx + 10, cy + 7, 0xFF30251F);
        context.fill(cx - 8, cy - 6, cx + 8, cy + 5, 0xFFC69A53);
        context.fill(cx - 4, cy - 4, cx + 4, cy + 3, 0xFF201915);
        context.fill(cx - 2, cy - 2, cx + 2, cy + 1, 0xFFFFE5A1);
        context.fill(cx - 5, cy - 10, cx + 1, cy - 7, 0xFFFFE5A1);
        // Shortcut stamp sits on the lower edge of the cover.
        context.fill(r.x + r.w - 19, r.y + r.h - 17, r.x + r.w - 5, r.y + r.h - 4, 0xFF201915);
        centered(context, keyLabel(), r.x + r.w - 12, r.y + r.h - 15, 0xFFFFE5A1);
    }

    private static void drawMiniBook(DrawContext context, int x, int y) {
        context.fill(x, y, x + 12, y + 15, 0xFFEAD8B8);
        context.fill(x + 1, y + 1, x + 6, y + 14, 0xFFFFF7E8);
        context.fill(x + 7, y + 1, x + 11, y + 14, 0xFFD7C5A4);
        context.fill(x + 6, y, x + 7, y + 15, 0xFFB6533D);
        context.fill(x + 2, y + 4, x + 5, y + 5, 0xFFC69A53);
        context.fill(x + 8, y + 4, x + 10, y + 5, 0xFFC69A53);
    }

    public static boolean handleAlbumClick(MinecraftClient client, double mouseX, double mouseY) {
        boolean supportedScreen = client != null && client.currentScreen == null;
        if (client == null || client.player == null || !supportedScreen
                || PhotoClient.isViewfinderActive() || !hasAlbumToken(client)) return false;
        Rect r = tabBounds(client.getWindow().getScaledWidth(), client.getWindow().getScaledHeight());
        if (mouseX < r.x || mouseX > r.x + r.w || mouseY < r.y || mouseY > r.y + r.h) return false;
        if (client.currentScreen != null) client.setScreen(null);
        PhotoClient.openAlbum();
        return true;
    }

    public static void clear() {
        MinecraftClient client = MinecraftClient.getInstance();
        revealing = false;
        discardLatestOwnedTexture(client);
    }

    private static void drawPhotoBorder(DrawContext context, int x, int y, int width, int height) {
        if (width < 8 || height < 8) return;
        // A clean white instant-photo mat with a distinct black outer keyline;
        // avoid the old checkerboard/perforated appearance.
        int white = Math.max(3, Math.min(8, Math.min(width, height) / 48));
        int black = Math.max(1, white / 3);
        context.fill(x, y, x + width, y + white, 0xFFF8F8F8);
        context.fill(x, y + height - white, x + width, y + height, 0xFFF8F8F8);
        context.fill(x, y, x + white, y + height, 0xFFF8F8F8);
        context.fill(x + width - white, y, x + width, y + height, 0xFFF8F8F8);
        context.fill(x, y, x + width, y + black, 0xFF111111);
        context.fill(x, y + height - black, x + width, y + height, 0xFF111111);
        context.fill(x, y, x + black, y + height, 0xFF111111);
        context.fill(x + width - black, y, x + width, y + height, 0xFF111111);
    }

    private static void drawImageFill(DrawContext context, Identifier texture, int x, int y, int w, int h) {
        double targetAspect = (double) w / Math.max(1, h);
        double sourceAspect = (double) PhotoPng.WIDTH / PhotoPng.HEIGHT;
        int u = 0, v = 0, sourceW = PhotoPng.WIDTH, sourceH = PhotoPng.HEIGHT;
        if (sourceAspect > targetAspect) {
            sourceW = (int) (PhotoPng.HEIGHT * targetAspect);
            u = (PhotoPng.WIDTH - sourceW) / 2;
        } else if (sourceAspect < targetAspect) {
            sourceH = (int) (PhotoPng.WIDTH / targetAspect);
            v = (PhotoPng.HEIGHT - sourceH) / 2;
        }
        context.drawTexture(texture, x, y, w, h, u, v, sourceW, sourceH,
                PhotoPng.WIDTH, PhotoPng.HEIGHT);
    }

    private static Rect tabBounds(int width, int height) {
        int w = Math.max(38, Math.min(44, width / 24));
        int h = Math.max(44, Math.min(58, height / 10));
        // Vanilla hotbar spans 182 GUI pixels. Dock the book just outside its
        // left edge, with a small two-pixel gutter rather than a floating gap.
        int hotbarHalf = 91;
        int gap = 38;
        int x = Math.max(3, width / 2 - hotbarHalf - gap - w);
        int y = height - h;
        return new Rect(x, y, w, h);
    }

    private static String keyLabel() {
        return PolaroidStoryClient.albumKeyLabel();
    }

    private static void centered(DrawContext context, String text, int centerX, int y, int color) {
        MinecraftClient client = MinecraftClient.getInstance();
        context.drawCenteredTextWithShadow(client.textRenderer, text, centerX, y, color);
    }

    private static float ease(float value) {
        float t = Math.max(0.0f, Math.min(1.0f, value));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    private record Rect(int x, int y, int w, int h) {}
}
