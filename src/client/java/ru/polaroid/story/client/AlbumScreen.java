package ru.polaroid.story.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import ru.polaroid.story.album.AchievementCatalog;
import ru.polaroid.story.album.PhotoMetadata;
import ru.polaroid.story.album.PhotoPng;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Original procedural pixel-journal UI. No reference photograph or raster book
 * texture is used: every panel, stitch, tab and decoration is drawn in code.
 */
public final class AlbumScreen extends Screen {
    private static final int PAGE_SIZE = 8;
    private static final int TOTAL_STORY_PAGES = 3;
    private static final ItemStack BED_ICON = new ItemStack(Items.RED_BED);
    private static final int INK = 0xFF30251F;
    private static final int DEEP = 0xFF201915;
    private static final int PAPER = 0xFFEAD8B8;
    private static final int PAPER_LIGHT = 0xFFFFF7E8;
    private static final int TEAL = 0xFF47786C;
    private static final int CORAL = 0xFFB6533D;
    private static final int GOLD = 0xFFC69A53;
    private static final int MUTED = 0xFF76675A;
    private static final int WHITE = 0xFFFFFCF2;
    private static final int LEATHER = 0xFF493529;
    private static final int LEATHER_LIGHT = 0xFF6B4935;
    private static final int RULE = 0xFFD7C5A4;
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd.MM.yyyy • HH:mm")
            .withZone(ZoneId.systemDefault());

    private final boolean personal;
    private final List<CardHit> cardHits = new ArrayList<>();
    private final List<EditHit> editHits = new ArrayList<>();
    private final List<HintHit> hintHits = new ArrayList<>();
    private UUID selectedId;
    private int selectedHintSlot = -1;
    private List<PhotoMetadata> visible = new ArrayList<>();
    private PhotoMetadata[] storySlots = new PhotoMetadata[TOTAL_STORY_PAGES * PAGE_SIZE];
    private int page;
    private Rect panel = new Rect(0, 0, 0, 0);
    private Rect content = new Rect(0, 0, 0, 0);
    private Rect previousButton = new Rect(0, 0, 0, 0);
    private Rect nextButton = new Rect(0, 0, 0, 0);
    private Rect mainTab = new Rect(0, 0, 0, 0);
    private Rect personalTab = new Rect(0, 0, 0, 0);
    private Rect backButton = new Rect(0, 0, 0, 0);
    private boolean compact;
    private int headerHeight;
    private int footerHeight;

    public AlbumScreen(boolean personal, UUID selectedId) {
        super(Text.literal(personal ? "Polaroid Story — Личное портфолио" : "Polaroid Story — Сюжетный альбом"));
        this.personal = personal;
        this.selectedId = selectedId;
    }

    @Override
    protected void init() {
        photosChanged();
    }

    private boolean detailMode() {
        return (selectedId != null && find(selectedId) != null) || hintDetailMode();
    }

    private boolean hintDetailMode() {
        return !personal && selectedHintSlot == AchievementCatalog.SLEEP_SLOT_INDEX
                && AlbumClient.isSleepTaskUnlocked() && storySlots[AchievementCatalog.SLEEP_SLOT_INDEX] == null;
    }

    private void switchTab(boolean newPersonal) {
        if (client == null || personal == newPersonal || (newPersonal && !isPortfolioUnlocked())) return;
        client.setScreen(new AlbumScreen(newPersonal, null));
        AlbumClient.requestSync();
    }

    /** Portfolio stays intentionally locked until its story achievement is designed. */
    private boolean isPortfolioUnlocked() {
        return AlbumClient.isPortfolioUnlocked();
    }

    public void photosChanged() {
        if (client == null || client.player == null) return;
        visible = AlbumClient.photos(personal, client.player.getUuid());
        rebuildStorySlots();
        page = Math.max(0, Math.min(page, pageCount() - 1));
        if (selectedId != null && find(selectedId) == null) selectedId = null;
        if (selectedHintSlot >= 0 && !hintDetailMode()) selectedHintSlot = -1;
        preloadPage();
    }

    private void rebuildStorySlots() {
        storySlots = new PhotoMetadata[TOTAL_STORY_PAGES * PAGE_SIZE];
        if (personal) return;
        // First pass: place photos that belong to a fixed story cell (keep the newest photo per cell).
        for (PhotoMetadata photo : visible) {
            int fixed = AchievementCatalog.storySlotFor(photo);
            if (fixed >= 0 && fixed < storySlots.length && storySlots[fixed] == null) {
                storySlots[fixed] = photo;
            }
        }
        // Second pass: place any remaining unmapped story photos in the first open slot.
        int cursor = 0;
        for (PhotoMetadata photo : visible) {
            int fixed = AchievementCatalog.storySlotFor(photo);
            if (fixed >= 0 && fixed < storySlots.length) continue;
            while (cursor < storySlots.length && storySlots[cursor] != null) cursor++;
            if (cursor < storySlots.length) {
                storySlots[cursor] = photo;
                cursor++;
            }
        }
    }

    private PhotoMetadata find(UUID id) {
        for (PhotoMetadata photo : visible) if (photo.id.equals(id)) return photo;
        return null;
    }

    private int pageCount() {
        return personal ? Math.max(1, (visible.size() + PAGE_SIZE - 1) / PAGE_SIZE) : TOTAL_STORY_PAGES;
    }

    private void preloadPage() {
        int first = page * PAGE_SIZE;
        if (personal) {
            for (int i = first; i < Math.min(visible.size(), first + PAGE_SIZE); i++) {
                AlbumClient.ensureImage(visible.get(i).id);
            }
            return;
        }
        for (int i = first; i < Math.min(storySlots.length, first + PAGE_SIZE); i++) {
            if (storySlots[i] != null) AlbumClient.ensureImage(storySlots[i].id);
        }
    }

    private void setPage(int newPage) {
        int limited = Math.max(0, Math.min(newPage, pageCount() - 1));
        if (limited == page && selectedId == null && selectedHintSlot < 0) return;
        page = limited;
        selectedId = null;
        selectedHintSlot = -1;
        preloadPage();
    }

    private void selectRelative(int direction) {
        if (visible.isEmpty()) return;
        int current = 0;
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).id.equals(selectedId)) {
                current = i;
                break;
            }
        }
        int next = Math.max(0, Math.min(visible.size() - 1, current + direction));
        selectedId = visible.get(next).id;
        AlbumClient.ensureImage(selectedId);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        context.fill(0, 0, width, height, 0xF018211E);
        drawBackdrop(context);
        computeLayout();
        drawJournal(context);
        drawHeader(context, mouseX, mouseY);
        cardHits.clear();
        editHits.clear();
        hintHits.clear();
        if (hintDetailMode()) {
            renderSleepHintDetail(context);
        } else if (detailMode()) {
            renderDetail(context);
        } else {
            renderGrid(context, mouseX, mouseY);
            drawPageButtons(context, mouseX, mouseY);
        }
        drawFooter(context, mouseX, mouseY);
    }

    private void computeLayout() {
        compact = width < 640 || height < 420;
        int margin = compact ? 6 : 14;
        int panelWidth = Math.min(1040, Math.max(1, width - margin * 2));
        int panelHeight = Math.min(660, Math.max(1, height - margin * 2));
        panel = new Rect((width - panelWidth) / 2, (height - panelHeight) / 2, panelWidth, panelHeight);
        headerHeight = compact ? 36 : 52;
        footerHeight = compact ? 34 : 48;
        int padding = compact ? 8 : 18;
        int contentY = panel.y + headerHeight + (compact ? 2 : 8);
        int contentHeight = Math.max(20, panel.h - headerHeight - footerHeight - (compact ? 4 : 16));
        boolean detail = detailMode();
        int arrowWidth = compact ? 24 : 38;
        int arrowHeight = compact ? 36 : 54;
        int railGap = compact ? 4 : 8;
        // Page arrows live in dedicated side rails, vertically centered next
        // to the spread. Detail view uses the full width and has no page rails.
        int rail = detail ? 0 : arrowWidth + railGap;
        content = new Rect(panel.x + padding + rail, contentY,
                Math.max(20, panel.w - (padding + rail) * 2), contentHeight);
        int arrowY = content.y + Math.max(0, (content.h - arrowHeight) / 2);
        int arrowInset = compact ? 6 : 10;
        previousButton = detail ? new Rect(0, 0, 0, 0)
                : new Rect(panel.x + arrowInset, arrowY, arrowWidth, arrowHeight);
        nextButton = detail ? new Rect(0, 0, 0, 0)
                : new Rect(panel.right() - arrowInset - arrowWidth, arrowY, arrowWidth, arrowHeight);

        int footerY = panel.bottom() - footerHeight + (compact ? 2 : 4);
        int buttonHeight = compact ? 20 : 28;
        int tabWidth = compact
                ? Math.max(58, Math.min(92, (panel.w - 140) / 2))
                : Math.min(190, Math.max(112, (panel.w - 280) / 2));
        int tabGap = compact ? 5 : 8;
        personalTab = new Rect(panel.right() - tabWidth - (compact ? 8 : 16), footerY, tabWidth, buttonHeight);
        mainTab = new Rect(personalTab.x - tabWidth - tabGap, footerY, tabWidth, buttonHeight);
        backButton = detail ? (compact
                ? new Rect(panel.x + 8, panel.y + 7, 74, 20)
                : new Rect(panel.x + 16, panel.y + 14, 112, 28)) : new Rect(0, 0, 0, 0);
    }

    private void drawBackdrop(DrawContext context) {
        int step = compact ? 30 : 42;
        for (int y = 0; y < height; y += step) {
            int shade = ((y / step) & 1) == 0 ? 0x0CFFFFFF : 0x08000000;
            context.fill(0, y, width, Math.min(height, y + step / 2), shade);
        }
        // Warm, restrained flecks make the leather cover feel tactile without
        // obscuring the album or competing with the photographs.
        for (int i = 0; i < 54; i++) {
            int x = Math.floorMod(i * 97 + 31, Math.max(1, width));
            int y = Math.floorMod(i * 53 + 17, Math.max(1, height));
            int size = compact ? 1 : 2;
            context.fill(x, y, x + size, y + size, (i % 3 == 0) ? 0x24C69A53 : 0x149EAF9A);
        }
    }

    private void drawJournal(DrawContext context) {
        // Leather-bound album, gilt edge, thick page block, inset paper spread.
        context.fill(panel.x + 10, panel.y + 12, panel.right() + 10, panel.bottom() + 12, 0x90000000);
        context.fill(panel.x + 4, panel.y + 5, panel.right() + 4, panel.bottom() + 5, LEATHER_LIGHT);
        context.fill(panel.x, panel.y, panel.right(), panel.bottom(), LEATHER);
        context.fill(panel.x + 2, panel.y + 2, panel.right() - 2, panel.bottom() - 2, GOLD);
        context.fill(panel.x + 5, panel.y + 5, panel.right() - 5, panel.bottom() - 5, INK);
        context.fill(panel.x + 8, panel.y + 8, panel.right() - 8, panel.bottom() - 8, PAPER);
        context.fill(panel.x + 11, panel.y + headerHeight - 2,
                panel.right() - 11, panel.bottom() - footerHeight + 2, PAPER_LIGHT);
        context.fill(panel.x + 12, panel.y + 12, panel.right() - 12, panel.y + 14, 0x55FFFFFF);
        context.fill(panel.x + 12, panel.bottom() - 14, panel.right() - 12, panel.bottom() - 12, 0x55302118);

        // Dotted binding stitches, embossed corner studs and center fold.
        int stitch = compact ? 10 : 15;
        for (int x = panel.x + 18; x < panel.right() - 18; x += stitch) {
            context.fill(x, panel.y + 5, x + 3, panel.y + 7, 0xFFC69A53);
            context.fill(x, panel.bottom() - 7, x + 3, panel.bottom() - 5, 0xFFC69A53);
        }
        for (int y = panel.y + 18; y < panel.bottom() - 18; y += stitch) {
            context.fill(panel.x + 5, y, panel.x + 7, y + 3, 0xFFC69A53);
            context.fill(panel.right() - 7, y, panel.right() - 5, y + 3, 0xFFC69A53);
        }
        int stud = compact ? 4 : 7;
        int[][] corners = {{panel.x + 16, panel.y + 16}, {panel.right() - 16 - stud, panel.y + 16},
                {panel.x + 16, panel.bottom() - 16 - stud}, {panel.right() - 16 - stud, panel.bottom() - 16 - stud}};
        for (int[] corner : corners) {
            context.fill(corner[0] - 1, corner[1] - 1, corner[0] + stud + 1, corner[1] + stud + 1, INK);
            context.fill(corner[0], corner[1], corner[0] + stud, corner[1] + stud, GOLD);
            context.fill(corner[0] + 1, corner[1] + 1, corner[0] + stud - 1, corner[1] + stud - 1, 0xFFFFE5A1);
        }
        context.fill(panel.x + panel.w / 2 - 1, panel.y + headerHeight,
                panel.x + panel.w / 2 + 1, panel.bottom() - footerHeight, 0x22A88D66);
    }

    private void drawHeader(DrawContext context, int mouseX, int mouseY) {
        if (detailMode()) {
            drawButton(context, backButton, "< НАЗАД", false, mouseX, mouseY);
            String title = hintDetailMode() ? "ПОДСКАЗКА • РЕДКАЯ КАРТОЧКА"
                    : (personal ? "ЛИЧНЫЙ КАДР" : "СЮЖЕТНЫЙ КАДР");
            centered(context, title, panel.x + panel.w / 2,
                    panel.y + (compact ? 10 : 20), compact ? 0.8f : 1.0f, INK);
        } else {
            int iconX = panel.x + (compact ? 8 : 18);
            int textX = panel.x + (compact ? 30 : 54);
            drawPixelCamera(context, iconX, panel.y + (compact ? 8 : 17), compact ? 1 : 2);
            scaled(context, "ПОЛАРОИД / СЮЖЕТ", textX, panel.y + (compact ? 6 : 15),
                    compact ? 1.0f : 2.0f, INK);
            String section = personal ? "ЛИЧНОЕ ПОРТФОЛИО" : "СЮЖЕТНЫЙ АЛЬБОМ";
            context.drawText(textRenderer, fit(section, panel.w / 2), textX,
                    panel.y + (compact ? 19 : 36), MUTED, false);
        }
        context.fill(panel.x + (compact ? 8 : 14), panel.y + headerHeight - 2,
                panel.right() - (compact ? 8 : 14), panel.y + headerHeight, INK);
    }

    private void renderGrid(DrawContext context, int mouseX, int mouseY) {
        int gap = compact ? 6 : 18;
        int spineWidth = compact ? 6 : 10;
        int pageWidth = (content.w - spineWidth - gap * 2) / 2;
        Rect left = new Rect(content.x, content.y, pageWidth, content.h);
        Rect spine = new Rect(content.x + pageWidth + gap, content.y, spineWidth, content.h);
        Rect right = new Rect(spine.right() + gap, content.y, pageWidth, content.h);
        context.fill(spine.x, spine.y, spine.right(), spine.bottom(), INK);
        for (int y = spine.y + (compact ? 5 : 8); y < spine.bottom() - 4; y += compact ? 12 : 18) {
            context.fill(spine.x + (compact ? 1 : 3), y, spine.right() - (compact ? 1 : 3),
                    y + (compact ? 4 : 7), GOLD);
        }
        int first = page * PAGE_SIZE;
        renderPage(context, left, first, mouseX, mouseY);
        renderPage(context, right, first + 4, mouseX, mouseY);
        if (personal && visible.isEmpty()) {
            centeredIn(context, "ПОРТФОЛИО ПОКА ПУСТО", content, content.y + content.h / 2, MUTED);
        }
    }

    private void renderPage(DrawContext context, Rect pageRect, int firstIndex, int mouseX, int mouseY) {
        int gap = compact ? 5 : 10;
        int cardWidth = (pageRect.w - gap) / 2;
        int cardHeight = (pageRect.h - gap) / 2;
        for (int slot = 0; slot < 4; slot++) {
            int x = pageRect.x + (slot % 2) * (cardWidth + gap);
            int y = pageRect.y + (slot / 2) * (cardHeight + gap);
            Rect card = new Rect(x, y, cardWidth, cardHeight);
            int photoIndex = firstIndex + slot;
            if (personal) {
                if (photoIndex < visible.size()) {
                    renderCard(context, card, visible.get(photoIndex), photoIndex, mouseX, mouseY);
                }
            } else {
                PhotoMetadata slotPhoto = photoIndex < storySlots.length ? storySlots[photoIndex] : null;
                if (slotPhoto != null) {
                    renderCard(context, card, slotPhoto, photoIndex, mouseX, mouseY);
                } else {
                    drawEmptyCard(context, card, photoIndex, mouseX, mouseY);
                }
            }
        }
    }

    private void drawEmptyCard(DrawContext context, Rect card, int photoIndex, int mouseX, int mouseY) {
        if (personal) return; // Private portfolio has no mystery/locked placeholders.
        if (photoIndex == AchievementCatalog.SLEEP_SLOT_INDEX && AlbumClient.isSleepTaskUnlocked()) {
            drawUnlockedSleepHintCard(context, card, photoIndex, mouseX, mouseY);
            return;
        }
        boolean firstPhotoPrompt = photoIndex == 0 && storySlots[0] == null;
        if (!firstPhotoPrompt) {
            drawLockedMysteryCard(context, card, photoIndex);
            return;
        }

        int inset = compact ? 5 : 9;
        context.fill(card.x + 4, card.y + 5, card.right() + 4, card.bottom() + 5, 0x2A241A12);
        context.fill(card.x, card.y, card.right(), card.bottom(), 0xFFDED0BA);
        context.fill(card.x + 2, card.y + 2, card.right() - 2, card.bottom() - 2, 0xFFFFF7E8);
        int captionHeight = compact ? 32 : 42;
        int imageW = Math.max(24, card.w - inset * 2);
        int imageH = Math.min(imageW * 3 / 4, Math.max(24, card.h - captionHeight - inset * 2));
        imageW = Math.min(imageW, imageH * 4 / 3);
        int imageX = card.x + (card.w - imageW) / 2;
        int imageY = card.y + inset;
        context.fill(imageX - 2, imageY - 2, imageX + imageW + 2, imageY + imageH + 2, INK);
        context.fill(imageX, imageY, imageX + imageW, imageY + imageH, 0xFFE9E0D2);
        dashedRect(context, imageX + 3, imageY + 3, imageX + imageW - 3, imageY + imageH - 3, 0x88796B59);
        int cx = imageX + imageW / 2;
        int cy = imageY + imageH / 2;
        context.fill(cx - 8, cy - 6, cx + 8, cy + 6, 0xFFB8AA95);
        context.fill(cx - 4, cy - 9, cx + 3, cy - 6, TEAL);
        context.fill(cx - 3, cy - 3, cx + 4, cy + 4, 0xFFE9E0D2);
        context.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFFB8AA95);
        context.fill(imageX + 5, imageY + 5, imageX + 8, imageY + 8, GOLD);

        int textX = card.x + inset;
        int textWidth = card.w - inset * 2;
        int titleY = imageY + imageH + (compact ? 5 : 7);
        context.drawText(textRenderer, fit("СДЕЛАЙТЕ ПЕРВОЕ ФОТО", textWidth), textX, titleY, TEAL, false);
        context.drawText(textRenderer, fit("Начните историю путешествий", textWidth), textX,
                titleY + (compact ? 11 : 14), MUTED, false);
    }

    private static int rarityForSlot(int photoIndex) {
        if (photoIndex == 22 || photoIndex == 23) return 3;
        if (photoIndex == 7 || photoIndex == 15 || photoIndex == 21) return 2;
        if ((photoIndex >= 4 && photoIndex <= 6)
                || (photoIndex >= 12 && photoIndex <= 14)
                || (photoIndex >= 18 && photoIndex <= 20)) return 1;
        return 0;
    }

    private static int rarityColor(int rarity) {
        return switch (rarity) {
            case 1 -> 0xFF5799E6;
            case 2 -> 0xFFC69A33;
            case 3 -> 0xFFE23F42;
            default -> 0xFF8C8C8C;
        };
    }

    private static int rarityFaceColor(int rarity) {
        return switch (rarity) {
            case 1 -> 0xFFB9D6FA;
            case 2 -> 0xFFFFE69A;
            case 3 -> 0xFFEF7478;
            default -> 0xFFD0D0D0;
        };
    }

    private void drawLockedMysteryCard(DrawContext context, Rect card, int photoIndex) {
        int rarity = rarityForSlot(photoIndex);
        int rarityColor = rarityColor(rarity);
        int faceColor = rarityFaceColor(rarity);
        int inset = compact ? 5 : 9;
        context.fill(card.x + 4, card.y + 5, card.right() + 4, card.bottom() + 5, 0x22000000);
        context.fill(card.x, card.y, card.right(), card.bottom(), rarityColor);
        context.fill(card.x + 2, card.y + 2, card.right() - 2, card.bottom() - 2, faceColor);
        int captionHeight = compact ? 32 : 42;
        int imageW = Math.max(24, card.w - inset * 2);
        int imageH = Math.min(imageW * 3 / 4, Math.max(24, card.h - captionHeight - inset * 2));
        imageW = Math.min(imageW, imageH * 4 / 3);
        int imageX = card.x + (card.w - imageW) / 2;
        int imageY = card.y + inset;
        context.fill(imageX - 2, imageY - 2, imageX + imageW + 2, imageY + imageH + 2, rarityColor);
        context.fill(imageX, imageY, imageX + imageW, imageY + imageH, faceColor);
        int dashColor = 0x997F7B74;
        int innerLeft = imageX + 3, innerTop = imageY + 3;
        int innerRight = imageX + imageW - 3, innerBottom = imageY + imageH - 3;
        dashedRect(context, innerLeft, innerTop, innerRight, innerBottom, dashColor);
        int corner = 4;
        context.fill(innerLeft, innerTop, innerLeft + corner, innerTop + corner, dashColor);
        context.fill(innerRight - corner, innerTop, innerRight, innerTop + corner, dashColor);
        context.fill(innerLeft, innerBottom - corner, innerLeft + corner, innerBottom, dashColor);
        context.fill(innerRight - corner, innerBottom - corner, innerRight, innerBottom, dashColor);
        int cx = imageX + imageW / 2;
        int cy = imageY + imageH / 2;
        // Simple locked-achievement glyph; details stay deliberately concealed.
        context.fill(cx - 7, cy - 8, cx + 7, cy + 2, 0xFF77736E);
        context.fill(cx - 5, cy - 6, cx + 5, cy, 0xFFBDBAB4);
        context.fill(cx - 8, cy - 1, cx + 8, cy + 8, 0xFF77736E);
        context.fill(cx - 1, cy + 1, cx + 2, cy + 5, 0xFFBDBAB4);
        int textX = card.x + inset;
        int textWidth = card.w - inset * 2;
        int titleY = imageY + imageH + (compact ? 5 : 7);
        Text cipher = Text.literal("???????").formatted(Formatting.OBFUSCATED);
        context.drawText(textRenderer, cipher, textX, titleY, rarityColor, false);
        context.drawText(textRenderer, "ЗАКРЫТО", textX,
                titleY + (compact ? 11 : 14), 0xFF8E8A84, false);
    }

    private void drawUnlockedSleepHintCard(DrawContext context, Rect card, int photoIndex, int mouseX, int mouseY) {
        int rarity = rarityForSlot(photoIndex);
        int borderColor = rarityColor(rarity);
        int faceColor = rarityFaceColor(rarity);
        boolean hovered = card.contains(mouseX, mouseY);
        int inset = compact ? 5 : 9;
        hintHits.add(new HintHit(card, photoIndex));

        context.fill(card.x + 4, card.y + 5, card.right() + 4, card.bottom() + 5, 0x2E1A2A3D);
        context.fill(card.x, card.y, card.right(), card.bottom(), hovered ? GOLD : borderColor);
        context.fill(card.x + 2, card.y + 2, card.right() - 2, card.bottom() - 2, hovered ? 0xFFD9EBFF : faceColor);

        int captionHeight = compact ? 32 : 42;
        int imageW = Math.max(24, card.w - inset * 2);
        int imageH = Math.min(imageW * 3 / 4, Math.max(24, card.h - captionHeight - inset * 2));
        imageW = Math.min(imageW, imageH * 4 / 3);
        int imageX = card.x + (card.w - imageW) / 2;
        int imageY = card.y + inset;
        context.fill(imageX - 2, imageY - 2, imageX + imageW + 2, imageY + imageH + 2, borderColor);
        context.fill(imageX, imageY, imageX + imageW, imageY + imageH, 0xFFEAF3FF);
        dashedRect(context, imageX + 3, imageY + 3, imageX + imageW - 3, imageY + imageH - 3, 0xAA5799E6);

        // Draw the real Minecraft red bed item icon centered in the unlocked card.
        int cx = imageX + imageW / 2;
        int cy = imageY + imageH / 2;
        float iconScale = compact ? 1.5f : 2.1f;
        context.getMatrices().push();
        context.getMatrices().translate(cx, cy, 0);
        context.getMatrices().scale(iconScale, iconScale, 1.0f);
        context.drawItem(BED_ICON, -8, -8);
        context.getMatrices().pop();

        int textX = card.x + inset;
        int textWidth = card.w - inset * 2;
        int titleY = imageY + imageH + (compact ? 5 : 7);
        context.drawText(textRenderer, fit("ПОСПИТЕ РЯДОМ", textWidth), textX, titleY, 0xFF285999, false);
        context.drawText(textRenderer, fit("Нажмите для подсказки", textWidth), textX,
                titleY + (compact ? 11 : 14), 0xFF56749A, false);
    }

    private void renderSleepHintDetail(DrawContext context) {
        int rarityColor = rarityColor(1);
        int faceColor = rarityFaceColor(1);
        int gap = compact ? 8 : 18;
        int leftWidth = (content.w - gap) * (compact ? 48 : 52) / 100;
        Rect left = new Rect(content.x, content.y, leftWidth, content.h);
        Rect right = new Rect(left.right() + gap, content.y, content.w - leftWidth - gap, content.h);

        // Left frame: enlarged Minecraft red bed icon on a rare blue polaroid mount.
        context.fill(left.x, left.y, left.right(), left.bottom(), INK);
        context.fill(left.x + 3, left.y + 3, left.right() - 3, left.bottom() - 3, 0xFF1F344D);
        int cardW = Math.min(left.w - (compact ? 24 : 56), (left.h - (compact ? 28 : 64)) * 4 / 3);
        int cardH = cardW * 3 / 4;
        int cardX = left.x + (left.w - cardW) / 2;
        int cardY = left.y + (left.h - cardH) / 2;
        context.fill(cardX - 6, cardY - 6, cardX + cardW + 6, cardY + cardH + 6, rarityColor);
        context.fill(cardX, cardY, cardX + cardW, cardY + cardH, faceColor);
        dashedRect(context, cardX + 8, cardY + 8, cardX + cardW - 8, cardY + cardH - 8, 0xAA3D6DA8);

        float iconScale = compact ? 3.5f : 5.0f;
        context.getMatrices().push();
        context.getMatrices().translate(cardX + cardW / 2.0f, cardY + cardH / 2.0f, 0);
        context.getMatrices().scale(iconScale, iconScale, 1.0f);
        context.drawItem(BED_ICON, -8, -8);
        context.getMatrices().pop();

        // Right panel: concise task clue + bed icon next to "Поспите рядом".
        pixelPanel(context, right, PAPER_LIGHT, INK, rarityColor);
        int padding = compact ? 10 : 18;
        int x = right.x + padding;
        int y = right.y + (compact ? 12 : 22);
        int textWidth = right.w - padding * 2;
        context.drawText(textRenderer, "РЕДКАЯ КАРТОЧКА • ПОДСКАЗКА", x, y, rarityColor, false);
        y += compact ? 14 : 22;

        float titleScale = compact ? 1.25f : 1.9f;
        String hintTitle = AchievementCatalog.SLEEP_HINT;
        scaled(context, fit(hintTitle, Math.max(40, (int) ((textWidth - 28) / titleScale))),
                x, y, titleScale, INK);
        int titleW = (int) (textRenderer.getWidth(hintTitle) * titleScale);
        int iconX = Math.min(right.right() - padding - 18, x + titleW + 8);
        int iconY = y + Math.round((textRenderer.fontHeight * titleScale - 16.0f) * 0.5f);
        context.drawItem(BED_ICON, iconX, iconY);

        y += (int) (textRenderer.fontHeight * titleScale) + (compact ? 8 : 14);
        context.fill(x, y, right.right() - padding, y + (compact ? 2 : 3), GOLD);
        y += compact ? 10 : 16;

        int lineHeight = compact ? 10 : 13;
        y = drawWrapped(context, AchievementCatalog.SLEEP_HINT_DESCRIPTION, x, y, textWidth, 8, INK, lineHeight);
        y += compact ? 10 : 16;
        if (y < right.bottom() - 28) {
            context.fill(x, y, right.right() - padding, y + 1, RULE);
            y += 8;
            drawWrapped(context,
                    "Когда вы оба ляжете в соседние кровати, начнётся сцена. Один из вас сделает снимок.",
                    x, y, textWidth, 4, MUTED, lineHeight - 1);
        }
    }

    private void renderCard(DrawContext context, Rect card, PhotoMetadata photo, int slotIndex, int mouseX, int mouseY) {
        AchievementCatalog.Achievement achievement = AchievementCatalog.forPhoto(photo);
        int cardRarity = rarityForSlot(Math.max(0, slotIndex));
        int cardRarityColor = rarityColor(cardRarity);
        int cardFaceColor = rarityFaceColor(cardRarity);
        cardHits.add(new CardHit(card, photo.id));
        int pad = compact ? 5 : 10;
        int metaHeight = compact ? 38 : 48;
        int topStrip = compact ? 13 : 18;
        int imageMaxH = Math.max(24, card.h - metaHeight - topStrip - pad * 2);
        int imageW = Math.max(24, card.w - pad * 2);
        int imageH = imageW * 3 / 4;
        if (imageH > imageMaxH) {
            imageH = imageMaxH;
            imageW = imageH * 4 / 3;
        }
        int imageX = card.x + (card.w - imageW) / 2;
        int cardW = imageW + pad * 2;
        int cardX = card.x + (card.w - cardW) / 2;
        int cardH = topStrip + imageH + metaHeight + pad;
        int cardY = card.y + Math.max(0, (card.h - cardH) / 2);

        // Layered instant-photo mount with a linen-paper face and raised shadow.
        context.fill(cardX + 4, cardY + 5, cardX + cardW + 5, cardY + cardH + 5, 0x3D21170F);
        context.fill(cardX + 2, cardY + 2, cardX + cardW + 2, cardY + cardH + 2, 0x5570604D);
        context.fill(cardX, cardY, cardX + cardW, cardY + cardH, cardRarityColor);
        context.fill(cardX + 2, cardY + 2, cardX + cardW - 2, cardY + cardH - 2, cardFaceColor);
        context.fill(cardX + 4, cardY + 4, cardX + cardW - 4, cardY + topStrip, cardFaceColor);
        int accent = personal ? CORAL : cardRarityColor;
        context.fill(cardX + 5, cardY + 5, cardX + 8, cardY + topStrip - 1, accent);
        String chapterLabel = personal
                ? fit(photo.photographerName == null ? "Игрок" : photo.photographerName, cardW - 54)
                : (!personal && slotIndex == AchievementCatalog.SLEEP_SLOT_INDEX ? "✓ Редкая" : "Глава " + (page + 1));
        int chapterColor = (!personal && slotIndex == AchievementCatalog.SLEEP_SLOT_INDEX) ? 0xFF1F6E3D : MUTED;
        context.drawText(textRenderer, chapterLabel, cardX + (compact ? 11 : 16),
                cardY + (topStrip - textRenderer.fontHeight) / 2, chapterColor, false);
        String date = DATE_FORMAT.format(Instant.ofEpochMilli(photo.timestamp));
        int dateW = textRenderer.getWidth(date);
        if (cardW > dateW + (compact ? 72 : 92)) {
            context.drawText(textRenderer, date, cardX + cardW - dateW - (compact ? 8 : 12),
                    cardY + (topStrip - textRenderer.fontHeight) / 2, MUTED, false);
        }

        int mat = compact ? 3 : 5;
        context.fill(imageX - mat, cardY + topStrip, imageX + imageW + mat,
                cardY + topStrip + imageH + mat * 2, cardRarityColor);
        drawPhoto(context, photo, imageX, cardY + topStrip + mat, imageW, imageH);
        // Small paper corners and a fine inner keyline make the print feel mounted.
        context.fill(imageX, cardY + topStrip + mat, imageX + (compact ? 9 : 15),
                cardY + topStrip + mat + (compact ? 2 : 3), 0x99FFF7E8);
        context.fill(imageX + imageW - (compact ? 9 : 15), cardY + topStrip + mat + imageH - (compact ? 2 : 3),
                imageX + imageW, cardY + topStrip + mat + imageH, 0x557A6856);
        if (personal) {
            Rect brush = new Rect(imageX + imageW - 22, cardY + topStrip + mat + 4, 18, 18);
            boolean hovered = brush.contains(mouseX, mouseY);
            context.fill(brush.x + 1, brush.y + 2, brush.right() + 2, brush.bottom() + 2, 0x70000000);
            context.fill(brush.x, brush.y, brush.right(), brush.bottom(), INK);
            context.fill(brush.x + 1, brush.y + 1, brush.right() - 1, brush.bottom() - 1,
                    hovered ? 0xFFC69A53 : 0xFFFFF7E8);
            context.fill(brush.x + 3, brush.y + 3, brush.right() - 3, brush.bottom() - 3,
                    hovered ? 0xFF493529 : 0xFF6B4935);
            // A clearly readable diagonal pencil: gold barrel, dark outline,
            // pale ferrule and sharpened graphite tip.
            context.fill(brush.x + 6, brush.y + 5, brush.x + 9, brush.y + 7, 0xFF201915);
            context.fill(brush.x + 8, brush.y + 7, brush.x + 11, brush.y + 10, 0xFF201915);
            context.fill(brush.x + 10, brush.y + 9, brush.x + 13, brush.y + 12, 0xFF201915);
            context.fill(brush.x + 7, brush.y + 5, brush.x + 9, brush.y + 7, 0xFFFFD47A);
            context.fill(brush.x + 9, brush.y + 7, brush.x + 11, brush.y + 9, 0xFFFFD47A);
            context.fill(brush.x + 11, brush.y + 9, brush.x + 13, brush.y + 11, 0xFFFFD47A);
            context.fill(brush.x + 13, brush.y + 11, brush.x + 15, brush.y + 14, 0xFF30251F);
            context.fill(brush.x + 7, brush.y + 4, brush.x + 8, brush.y + 5, 0xFFF7E8C8);
            editHits.add(new EditHit(brush, photo.id));
        }

        int captionY = cardY + topStrip + imageH + mat * 2 + (compact ? 4 : 7);
        int textX = cardX + (compact ? 8 : 13);
        int textWidth = cardW - (compact ? 16 : 26);
        String caption = personal
                ? (photo.description == null || photo.description.isBlank()
                        ? (photo.caption == null || photo.caption.isBlank() ? "Без описания" : photo.caption)
                        : photo.description)
                : achievement.summary();
        int lineHeight = compact ? 9 : 11;
        int availableLines = Math.max(1, Math.min(compact ? 2 : 3,
                (cardY + cardH - pad - captionY) / lineHeight));
        drawWrapped(context, caption, textX, captionY, textWidth, availableLines,
                personal ? INK : MUTED, lineHeight);
    }

    private void renderDetail(DrawContext context) {
        PhotoMetadata photo = find(selectedId);
        if (photo == null) return;
        AchievementCatalog.Achievement achievement = AchievementCatalog.forPhoto(photo);
        int gap = compact ? 8 : 18;
        int leftWidth = (content.w - gap) * (compact ? 52 : 56) / 100;
        Rect left = new Rect(content.x, content.y, leftWidth, content.h);
        Rect right = new Rect(left.right() + gap, content.y, content.w - leftWidth - gap, content.h);

        context.fill(left.x, left.y, left.right(), left.bottom(), INK);
        context.fill(left.x + 3, left.y + 3, left.right() - 3, left.bottom() - 3, 0xFF22334B);
        int maxWidth = left.w - (compact ? 20 : 42);
        int maxHeight = Math.max(20, left.h - (compact ? 44 : 82));
        int imageWidth = maxWidth;
        int imageHeight = imageWidth * 3 / 4;
        if (imageHeight > maxHeight) {
            imageHeight = maxHeight;
            imageWidth = imageHeight * 4 / 3;
        }
        int imageX = left.x + (left.w - imageWidth) / 2;
        int imageY = left.y + Math.max(compact ? 6 : 14,
                (left.h - imageHeight - (compact ? 28 : 48)) / 2);
        int outerFrame = compact ? 5 : 10;
        int innerFrame = compact ? 3 : 7;
        int captionSpace = compact ? 20 : 38;
        context.fill(imageX - outerFrame, imageY - outerFrame,
                imageX + imageWidth + outerFrame, imageY + imageHeight + captionSpace, DEEP);
        context.fill(imageX - innerFrame, imageY - innerFrame,
                imageX + imageWidth + innerFrame, imageY + imageHeight + captionSpace - 3, WHITE);
        context.fill(imageX - innerFrame, imageY - innerFrame,
                imageX + imageWidth + innerFrame, imageY - (compact ? 1 : 3), GOLD);
        drawPhoto(context, photo, imageX, imageY, imageWidth, imageHeight);
        if (personal) {
            String caption = photo.caption == null || photo.caption.isBlank() ? "Без названия" : photo.caption;
            centeredIn(context, fit(caption, left.w - 12), left,
                    imageY + imageHeight + (compact ? 7 : 15), WHITE);
        }

        pixelPanel(context, right, PAPER_LIGHT, INK, CORAL);
        int padding = compact ? 10 : 18;
        int x = right.x + padding;
        int y = right.y + (compact ? 10 : 20);
        int textWidth = right.w - padding * 2;
        context.drawText(textRenderer, personal ? "ЛИЧНЫЙ КАДР" : "ДОСТИЖЕНИЕ", x, y, CORAL, false);
        y += compact ? 11 : 16;
        float achievementScale = compact ? 1.15f : 2.0f;
        String displayTitle = achievement.title().isBlank() ? achievement.name() : achievement.title();
        scaled(context, fit(displayTitle, (int) (textWidth / achievementScale)), x, y,
                achievementScale, INK);
        y += compact ? 15 : 26;
        context.fill(x, y, right.right() - padding, y + (compact ? 2 : 3), GOLD);
        y += compact ? 6 : 14;
        int lineHeight = compact ? 9 : 12;
        int reservedForMeta = compact ? 34 : 58;
        int descriptionLines = Math.max(1, Math.min(compact ? 12 : 24,
                (right.bottom() - y - reservedForMeta) / lineHeight));
        String detailText = personal
                ? (photo.description == null || photo.description.isBlank() ? "Описание не добавлено." : photo.description)
                : achievement.description();
        y = drawWrapped(context, detailText, x, y, textWidth,
                descriptionLines, INK, lineHeight);

        if (personal) {
            // Private portfolio detail keeps only the owner's title and description.
        } else if (compact) {
            if (y < right.bottom() - 27) {
                context.fill(x, y, right.right() - padding, y + 1, 0xFFD7C7A5);
                y += 5;
                y = drawWrapped(context, "Участники: " + photo.participantNames(), x, y,
                        textWidth, 2, MUTED, 9);
                if (y < right.bottom() - 8) {
                    context.drawText(textRenderer, fit(DATE_FORMAT.format(Instant.ofEpochMilli(photo.timestamp)), textWidth),
                            x, y, MUTED, false);
                }
            }
        } else if (y < right.bottom() - 44) {
            y += 6;
            context.fill(x, y, right.right() - padding, y + 2, 0xFFD7C7A5);
            y += 10;
            y = drawWrapped(context, "Участники: " + photo.participantNames(), x, y,
                    textWidth, Math.min(2, Math.max(1, (right.bottom() - y - 20) / 11)), MUTED, 11);
            if (y < right.bottom() - 20) {
                String footer = DATE_FORMAT.format(Instant.ofEpochMilli(photo.timestamp));
                context.drawText(textRenderer, fit(footer, textWidth), x, y, MUTED, false);
            }
        }
    }

    private void drawPhoto(DrawContext context, PhotoMetadata photo, int x, int y, int width, int height) {
        Identifier texture = AlbumClient.texture(photo.id);
        if (texture != null) {
            context.drawTexture(texture, x, y, width, height, 0, 0,
                    PhotoPng.WIDTH, PhotoPng.HEIGHT, PhotoPng.WIDTH, PhotoPng.HEIGHT);
            return;
        }
        context.fill(x, y, x + width, y + height, 0xFFD7C7A5);
        for (int i = 0; i < 4; i++) {
            context.fill(x + 8 + i * 12, y + 8 + i * 6, x + 16 + i * 12, y + 12 + i * 6, GOLD);
        }
        centeredIn(context, fit("ЗАГРУЗКА КАДРА…", width - 4), new Rect(x, y, width, height),
                y + height / 2 - 4, INK);
        AlbumClient.ensureImage(photo.id);
    }

    private void drawPageButtons(DrawContext context, int mouseX, int mouseY) {
        if (page > 0) drawButton(context, previousButton, "<", false, mouseX, mouseY);
        if (page < pageCount() - 1) drawButton(context, nextButton, ">", false, mouseX, mouseY);
    }

    private void drawFooter(DrawContext context, int mouseX, int mouseY) {
        context.fill(panel.x + (compact ? 8 : 14), panel.bottom() - footerHeight + 2,
                panel.right() - (compact ? 8 : 14), panel.bottom() - footerHeight + 4, INK);
        drawButton(context, mainTab, "СЮЖЕТ", !personal, mouseX, mouseY);
        if (isPortfolioUnlocked()) drawButton(context, personalTab, "ПОРТФОЛИО", personal, mouseX, mouseY);
        else drawLockedPortfolioTab(context, personalTab);
        String hint = detailMode()
                ? "Esc — назад   •   B — закрыть"
                : compact ? "← → страницы   •   Tab — раздел" : "← → страницы   •   Tab — раздел   •   F5 — обновить";
        int hintX = panel.x + (compact ? 8 : 18);
        int footerY = panel.bottom() - footerHeight + (compact ? 2 : 4);
        int buttonHeight = compact ? 20 : 28;
        String footerCounter;
        if (hintDetailMode()) {
            footerCounter = "Редкая карточка";
        } else if (detailMode()) {
            footerCounter = "Кадр " + (visible.indexOf(find(selectedId)) + 1) + " / " + visible.size();
        } else {
            int total = pageCount();
            footerCounter = personal && total == 1
                    ? "Стр. " + (page + 1)
                    : "Стр. " + (page + 1) + " / " + total;
        }
        int labelWidth = textRenderer.getWidth(footerCounter);
        int counterX = mainTab.x - labelWidth - (compact ? 6 : 10);
        context.drawText(textRenderer, footerCounter, counterX,
                footerY + (buttonHeight - textRenderer.fontHeight) / 2, MUTED, false);
        int maxWidth = Math.max(20, counterX - hintX - 8);
        context.drawText(textRenderer, fit(hint, maxWidth), hintX,
                footerY + (buttonHeight - textRenderer.fontHeight) / 2, MUTED, false);
    }

    private void drawButton(DrawContext context, Rect rect, String label, boolean activeOrDisabled,
                            int mouseX, int mouseY) {
        if (rect.w <= 0 || rect.h <= 0) return;
        boolean hovered = rect.contains(mouseX, mouseY);
        boolean tab = rect == mainTab || rect == personalTab;
        int fill = activeOrDisabled ? (tab ? TEAL : 0xFFD7C7A5) : (hovered ? GOLD : PAPER);
        context.fill(rect.x + 2, rect.y + 2, rect.right() + 2, rect.bottom() + 2, 0x40000000);
        context.fill(rect.x, rect.y, rect.right(), rect.bottom(), hovered ? GOLD : INK);
        context.fill(rect.x + 2, rect.y + 2, rect.right() - 2, rect.bottom() - 2, fill);
        int color = activeOrDisabled && tab ? WHITE : INK;
        centeredIn(context, fit(label, rect.w - 10), rect, rect.y + (rect.h - textRenderer.fontHeight) / 2, color);
    }

    private void drawLockedPortfolioTab(DrawContext context, Rect rect) {
        if (rect.w <= 0 || rect.h <= 0) return;
        context.fill(rect.x + 2, rect.y + 2, rect.right() + 2, rect.bottom() + 2, 0x30000000);
        context.fill(rect.x, rect.y, rect.right(), rect.bottom(), 0xFF625E58);
        context.fill(rect.x + 2, rect.y + 2, rect.right() - 2, rect.bottom() - 2, 0xFFB9B5AE);
        int lockX = rect.x + (compact ? 7 : 12);
        int lockY = rect.y + (rect.h - 12) / 2;
        context.fill(lockX + 2, lockY, lockX + 9, lockY + 6, 0xFF77736E);
        context.fill(lockX + 3, lockY + 2, lockX + 8, lockY + 6, 0xFFB9B5AE);
        context.fill(lockX, lockY + 5, lockX + 11, lockY + 13, 0xFF77736E);
        String label = fit("ПОРТФОЛИО", rect.w - (compact ? 24 : 34));
        context.drawText(textRenderer, label, lockX + 15,
                rect.y + (rect.h - textRenderer.fontHeight) / 2, 0xFF77736E, false);
    }

    private void pixelPanel(DrawContext context, Rect rect, int fill, int border, int accent) {
        context.fill(rect.x + 4, rect.y + 4, rect.right() + 4, rect.bottom() + 4, 0x30000000);
        context.fill(rect.x, rect.y, rect.right(), rect.bottom(), border);
        context.fill(rect.x + 3, rect.y + 3, rect.right() - 3, rect.bottom() - 3, fill);
        context.fill(rect.x + 3, rect.y + 3, rect.right() - 3, rect.y + 8, accent);
        context.fill(rect.x + 8, rect.y + 12, rect.x + 14, rect.y + 18, GOLD);
        context.fill(rect.right() - 14, rect.bottom() - 18, rect.right() - 8, rect.bottom() - 12, TEAL);
    }

    private void drawPixelCamera(DrawContext context, int x, int y, int unit) {
        context.fill(x + 2 * unit, y, x + 10 * unit, y + 2 * unit, INK);
        context.fill(x, y + 2 * unit, x + 12 * unit, y + 9 * unit, INK);
        context.fill(x + 2 * unit, y + 2 * unit, x + 10 * unit, y + 7 * unit, TEAL);
        context.fill(x + 4 * unit, y + 3 * unit, x + 8 * unit, y + 7 * unit, DEEP);
        context.fill(x + 5 * unit, y + 4 * unit, x + 7 * unit, y + 6 * unit, GOLD);
        context.fill(x + 8 * unit, y - unit, x + 10 * unit, y + unit, CORAL);
        context.fill(x + 10 * unit, y + 8 * unit, x + 12 * unit, y + 11 * unit, WHITE);
    }

    private void dashedRect(DrawContext context, int x1, int y1, int x2, int y2, int color) {
        dashedLine(context, x1, y1, x2, y1, color);
        dashedLine(context, x1, y2, x2, y2, color);
        dashedLine(context, x1, y1, x1, y2, color);
        dashedLine(context, x2, y1, x2, y2, color);
    }

    private void dashedLine(DrawContext context, int x1, int y1, int x2, int y2, int color) {
        boolean horizontal = y1 == y2;
        int length = horizontal ? x2 - x1 : y2 - y1;
        for (int offset = 0; offset < length; offset += 13) {
            int end = Math.min(length, offset + 7);
            if (horizontal) context.fill(x1 + offset, y1, x1 + end, y1 + 2, color);
            else context.fill(x1, y1 + offset, x1 + 2, y1 + end, color);
        }
    }

    private int drawWrapped(DrawContext context, String text, int x, int y, int maxWidth,
                            int maxLines, int color, int lineHeight) {
        List<String> lines = wrap(text, maxWidth);
        int count = Math.min(maxLines, lines.size());
        for (int i = 0; i < count; i++) {
            String line = lines.get(i);
            if (i == count - 1 && lines.size() > count) line = fit(line + "…", maxWidth);
            context.drawText(textRenderer, line, x, y + i * lineHeight, color, false);
        }
        return y + count * lineHeight;
    }

    private List<String> wrap(String text, int maxWidth) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        for (String paragraph : text.split("\\n")) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split(" ")) {
                if (word.isEmpty()) continue;
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (textRenderer.getWidth(candidate) <= maxWidth) {
                    line = new StringBuilder(candidate);
                } else {
                    if (!line.isEmpty()) lines.add(line.toString());
                    line = new StringBuilder(fit(word, maxWidth));
                }
            }
            if (!line.isEmpty()) lines.add(line.toString());
        }
        return lines;
    }

    private String fit(String value, int maxWidth) {
        if (value == null) return "";
        if (maxWidth <= 0) return "";
        if (textRenderer.getWidth(value) <= maxWidth) return value;
        return textRenderer.trimToWidth(value, Math.max(0, maxWidth - 8)) + "…";
    }

    private void scaled(DrawContext context, String text, int x, int y, float scale, int color) {
        context.getMatrices().push();
        context.getMatrices().translate(x, y, 0);
        context.getMatrices().scale(scale, scale, 1.0f);
        context.drawText(textRenderer, text, 0, 0, color, false);
        context.getMatrices().pop();
    }

    private void centered(DrawContext context, String text, int centerX, int y, float scale, int color) {
        int textWidth = (int) (textRenderer.getWidth(text) * scale);
        scaled(context, text, centerX - textWidth / 2, y, scale, color);
    }

    private void centeredIn(DrawContext context, String text, Rect rect, int y, int color) {
        int textWidth = textRenderer.getWidth(text);
        context.drawText(textRenderer, text, rect.x + (rect.w - textWidth) / 2, y, color, false);
    }

    private void playUiClick() {
        if (client != null) client.getSoundManager().play(
                PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1.0f));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (backButton.contains(mouseX, mouseY)) {
                playUiClick();
                selectedId = null;
                selectedHintSlot = -1;
                return true;
            }
            if (mainTab.contains(mouseX, mouseY)) {
                playUiClick();
                switchTab(false);
                return true;
            }
            if (personalTab.contains(mouseX, mouseY)) {
                if (isPortfolioUnlocked()) {
                    playUiClick();
                    switchTab(true);
                }
                return true;
            }
            if (!detailMode()) {
                for (EditHit hit : editHits) {
                    if (hit.rect.contains(mouseX, mouseY)) {
                        PhotoMetadata photo = find(hit.photoId);
                        if (photo != null) {
                            playUiClick();
                            client.setScreen(new PortfolioEditScreen(photo.id, photo.caption,
                                    photo.description, this));
                            return true;
                        }
                    }
                }
                if (page > 0 && previousButton.contains(mouseX, mouseY)) {
                    playUiClick();
                    setPage(page - 1);
                    return true;
                }
                if (page < pageCount() - 1 && nextButton.contains(mouseX, mouseY)) {
                    playUiClick();
                    setPage(page + 1);
                    return true;
                }
                for (HintHit hit : hintHits) {
                    if (hit.rect.contains(mouseX, mouseY)) {
                        playUiClick();
                        selectedId = null;
                        selectedHintSlot = hit.slotIndex;
                        return true;
                    }
                }
                for (CardHit hit : cardHits) {
                    if (hit.rect.contains(mouseX, mouseY)) {
                        selectedHintSlot = -1;
                        selectedId = hit.photoId;
                        AlbumClient.ensureImage(selectedId);
                        return true;
                    }
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (!detailMode() && verticalAmount != 0 && panel.contains(mouseX, mouseY)) {
            setPage(page + (verticalAmount < 0 ? 1 : -1));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_B) {
            close();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_F5) {
            AlbumClient.requestSync();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_TAB) {
            switchTab(!personal);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE && detailMode()) {
            selectedId = null;
            selectedHintSlot = -1;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_LEFT) {
            if (detailMode() && !hintDetailMode()) selectRelative(-1);
            else if (!detailMode() && page > 0) { playUiClick(); setPage(page - 1); }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_RIGHT) {
            if (detailMode() && !hintDetailMode()) selectRelative(1);
            else if (!detailMode() && page < pageCount() - 1) { playUiClick(); setPage(page + 1); }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

private record Rect(int x, int y, int w, int h) {
        private int right() { return x + w; }
        private int bottom() { return y + h; }
        private boolean contains(double pointX, double pointY) {
            return w > 0 && h > 0 && pointX >= x && pointX <= right() && pointY >= y && pointY <= bottom();
        }
    }

    private record CardHit(Rect rect, UUID photoId) {}
    private record EditHit(Rect rect, UUID photoId) {}
    private record HintHit(Rect rect, int slotIndex) {}
}
