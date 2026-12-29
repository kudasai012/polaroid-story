package ru.polaroid.story.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.OrderedText;
import net.minecraft.text.StringVisitable;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;
import ru.polaroid.story.album.AchievementCatalog;
import ru.polaroid.story.album.PhotoPng;

import java.util.List;
import java.util.UUID;

/** Fullscreen, non-pausing first-shared-photo celebration. */
public final class FriendAchievementScreen extends Screen {
    private static final int INK = 0xFF101827;
    private static final int PAPER = 0xFFF6E7C8;
    private static final int TEAL = 0xFF2A9D8F;
    private static final int CORAL = 0xFFE76F51;
    private static final int GOLD = 0xFFE9C46A;

    private final UUID photoId;
    private final String page;
    private final Screen previous;
    private final long openedAt = Util.getMeasuringTimeMs();
    private boolean closing;

    public FriendAchievementScreen(UUID photoId, Screen previous) {
        this(photoId, AchievementCatalog.FRIENDS_PAGE, previous);
    }

    public FriendAchievementScreen(UUID photoId, String page, Screen previous) {
        super(Text.literal(AchievementCatalog.forPage(page).title()));
        this.photoId = photoId;
        this.page = page == null ? AchievementCatalog.FRIENDS_PAGE : page;
        this.previous = previous;
    }

    @Override
    public void tick() {
        if (Util.getMeasuringTimeMs() - openedAt >= AchievementCatalog.DISPLAY_MS) close();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        // In particular, R is not an achievement or viewfinder binding.
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            close();
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void close() {
        if (closing) return;
        closing = true;
        if (client != null) client.setScreen(previous);
    }

    public void discard() {
        closing = true;
        if (client != null) client.setScreen(null);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // Deliberately do not call super: this screen owns every pixel.
        context.fill(0, 0, width, height, INK);
        context.fill(0, 0, width, Math.max(4, height / 90), TEAL);
        context.fill(0, height - Math.max(4, height / 90), width, height, CORAL);
        int margin = Math.max(18, Math.min(54, width / 24));
        context.fill(margin - 6, margin - 6, width - margin + 6, height - margin + 6, 0xFF22334B);
        context.fill(margin, margin, width - margin, height - margin, 0xFF17243A);

        boolean compact = width < 800 || height < 500;
        int contentY = margin + (compact ? 24 : 42);
        int contentHeight = height - contentY - margin - (compact ? 44 : 62);
        int photoWidth = compact ? Math.min(280, width * 42 / 100) : Math.min(520, width * 42 / 100);
        int photoHeight = photoWidth * 3 / 4;
        int maxPhotoHeight = Math.max(80, contentHeight - (compact ? 20 : 30));
        if (photoHeight > maxPhotoHeight) {
            photoHeight = maxPhotoHeight;
            photoWidth = photoHeight * 4 / 3;
        }
        int photoX = margin + (compact ? 14 : 28);
        int photoY = contentY + Math.max(0, (contentHeight - photoHeight) / 2);
        drawPhoto(context, photoX, photoY, photoWidth, photoHeight);

        int textX = photoX + photoWidth + (compact ? 20 : 42);
        int textWidth = Math.max(80, width - margin - 24 - textX);
        int y = contentY + (compact ? 4 : 22);
        centeredOrLeft(context, "ДОСТИЖЕНИЕ ПОЛУЧЕНО", textX, y, textWidth, 1.0f, GOLD);
        y += compact ? 24 : 34;
        AchievementCatalog.Achievement achievement = AchievementCatalog.forPage(page);
        float titleScale = compact ? 1.8f : 3.0f;
        drawFit(context, achievement.title(), textX, y, textWidth, titleScale, CORAL);
        y += (int) (textRenderer.fontHeight * titleScale) + (compact ? 14 : 24);
        context.fill(textX, y, textX + textWidth, y + 3, TEAL);
        y += compact ? 12 : 20;
        y = drawWrapped(context, achievement.summary(), textX, y, textWidth, PAPER);
        y += compact ? 8 : 14;
        if (y < height - margin - 42) {
            drawWrapped(context, "Этот кадр сохранён в общем альбоме.", textX, y, textWidth, GOLD);
        }

        long elapsed = Math.max(0, Util.getMeasuringTimeMs() - openedAt);
        long remaining = Math.max(0, AchievementCatalog.DISPLAY_MS - elapsed);
        int seconds = (int) ((remaining + 999) / 1000);
        String hint = "ЛКМ или Esc — закрыть  •  автоматически: " + seconds + " с";
        context.drawCenteredTextWithShadow(textRenderer, fit(hint, width - margin * 2),
                width / 2, height - margin - (compact ? 24 : 30), PAPER);
        int barWidth = width - margin * 2;
        int filled = (int) (barWidth * Math.min(1.0, elapsed / (double) AchievementCatalog.DISPLAY_MS));
        context.fill(margin, height - margin + 8, margin + barWidth, height - margin + 12, 0xFF22334B);
        context.fill(margin, height - margin + 8, margin + filled, height - margin + 12, GOLD);
    }

    private void drawPhoto(DrawContext context, int x, int y, int width, int height) {
        context.fill(x - 8, y - 8, x + width + 8, y + height + 8, PAPER);
        context.fill(x - 4, y - 4, x + width + 4, y + height + 4, GOLD);
        Identifier texture = AlbumClient.texture(photoId);
        if (texture != null) {
            context.drawTexture(texture, x, y, width, height, 0, 0,
                    PhotoPng.WIDTH, PhotoPng.HEIGHT, PhotoPng.WIDTH, PhotoPng.HEIGHT);
        } else {
            context.fill(x, y, x + width, y + height, 0xFFD7C7A5);
            context.drawCenteredTextWithShadow(textRenderer, "ЗАГРУЖАЕМ КАДР…",
                    x + width / 2, y + height / 2 - 4, INK);
        }
    }

    private int drawWrapped(DrawContext context, String value, int x, int y, int maxWidth, int color) {
        List<OrderedText> lines = textRenderer.wrapLines(StringVisitable.plain(value), Math.max(20, maxWidth));
        for (OrderedText line : lines) {
            context.drawText(textRenderer, line, x, y, color, false);
            y += textRenderer.fontHeight + 4;
        }
        return y;
    }

    private void centeredOrLeft(DrawContext context, String value, int x, int y, int maxWidth,
                                float scale, int color) {
        drawFit(context, value, x, y, maxWidth, scale, color);
    }

    private void drawFit(DrawContext context, String value, int x, int y, int maxWidth,
                         float scale, int color) {
        String fitted = fit(value, (int) (maxWidth / scale));
        context.getMatrices().push();
        context.getMatrices().translate(x, y, 0);
        context.getMatrices().scale(scale, scale, 1.0f);
        context.drawText(textRenderer, fitted, 0, 0, color, false);
        context.getMatrices().pop();
    }

    private String fit(String value, int maxWidth) {
        if (maxWidth <= 0) return "";
        if (textRenderer.getWidth(value) <= maxWidth) return value;
        return textRenderer.trimToWidth(value, Math.max(0, maxWidth - 8)) + "…";
    }
}
