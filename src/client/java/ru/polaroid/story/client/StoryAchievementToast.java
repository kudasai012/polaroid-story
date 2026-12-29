package ru.polaroid.story.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.toast.Toast;
import net.minecraft.client.toast.ToastManager;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.album.AchievementCatalog;

/**
 * Vanilla-style top-right achievement toast styled to match the circular constellation atlas.
 */
public final class StoryAchievementToast implements Toast {
    private static final long DISPLAY_MS = 5_200L;
    private static final int WIDTH = 196;
    private static final int HEIGHT = 36;

    private final ItemStack icon;
    private final String title;
    private final String subtitle;
    private final int accentColor;

    public StoryAchievementToast(String page, int rarity) {
        AchievementCatalog.Achievement achievement = AchievementCatalog.forPage(page);
        boolean isSleep = AchievementCatalog.SLEEP_PAGE.equals(page);
        this.icon = isSleep ? new ItemStack(Items.RED_BED) : new ItemStack(ModItems.CAMERA);
        this.title = achievement.title();
        String rarityName = switch (rarity) {
            case 3 -> "Мифическое";
            case 2 -> "Эпическое";
            case 1 -> "Редкое";
            default -> "Достижение";
        };
        this.subtitle = rarityName + " • [" + PolaroidStoryClient.skillTreeKeyLabel() + "] Древо";
        this.accentColor = switch (rarity) {
            case 3 -> 0xFFE2474A;
            case 2 -> 0xFFE5B43D;
            case 1 -> 0xFF5799E6;
            default -> 0xFFB8BFCE;
        };
    }

    @Override
    public int getWidth() {
        return WIDTH;
    }

    @Override
    public int getHeight() {
        return HEIGHT;
    }

    @Override
    public Visibility draw(DrawContext context, ToastManager manager, long startTime) {
        MinecraftClient client = manager.getClient();
        context.fill(0, 0, WIDTH, HEIGHT, 0xFF0E0F16);
        context.fill(0, 0, WIDTH, 1, accentColor);
        context.fill(0, HEIGHT - 1, WIDTH, HEIGHT, accentColor);
        context.fill(0, 0, 2, HEIGHT, accentColor);
        context.fill(WIDTH - 1, 0, WIDTH, HEIGHT, accentColor);
        context.fill(2, 2, WIDTH - 2, HEIGHT - 2, 0xFF181A24);

        context.fill(6, 7, 28, 29, accentColor);
        context.fill(7, 8, 27, 28, 0xFF10131C);
        context.drawItem(icon, 9, 10);

        context.drawText(client.textRenderer, subtitle, 34, 7, accentColor, false);
        context.drawText(client.textRenderer, title, 34, 19, 0xFFF7F2E8, false);

        return startTime >= DISPLAY_MS ? Visibility.HIDE : Visibility.SHOW;
    }
}
