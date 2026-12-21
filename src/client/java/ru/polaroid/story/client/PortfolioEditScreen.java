package ru.polaroid.story.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.sound.SoundEvents;
import net.minecraft.client.sound.PositionedSoundInstance;
import ru.polaroid.story.album.PhotoMetadata;

import java.util.UUID;

/** Private title/description editor for one personal portfolio photograph. */
public final class PortfolioEditScreen extends Screen {
    private static final int PANEL = 0xFF30251F;
    private static final int PAPER = 0xFFFFF7E8;
    private final UUID photoId;
    private final Screen parent;
    private final String initialTitle;
    private final String initialDescription;
    private TextFieldWidget titleField;
    private TextFieldWidget descriptionField;

    public PortfolioEditScreen(UUID photoId, String title, String description, Screen parent) {
        super(Text.literal("Правка личного кадра"));
        this.photoId = photoId;
        this.initialTitle = title == null ? "" : title;
        this.initialDescription = description == null ? "" : description;
        this.parent = parent;
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(520, width - 24);
        int x = (width - panelWidth) / 2;
        int y = height / 2 - 106;
        titleField = new PaperTextFieldWidget(textRenderer, x + 24, y + 43, panelWidth - 48, 22,
                Text.literal("Название"));
        titleField.setMaxLength(48);
        titleField.setText(initialTitle.equals("Без названия") ? "" : initialTitle);
        titleField.setPlaceholder(Text.literal("Название кадра…").formatted(Formatting.GRAY));
        addDrawableChild(titleField);

        descriptionField = new PaperTextFieldWidget(textRenderer, x + 24, y + 92, panelWidth - 48, 24,
                Text.literal("Описание"));
        descriptionField.setMaxLength(320);
        descriptionField.setText(initialDescription);
        descriptionField.setPlaceholder(Text.literal("Что хочется сохранить в памяти?").formatted(Formatting.GRAY));
        addDrawableChild(descriptionField);

        int buttonWidth = (panelWidth - 44) / 2;
        addDrawableChild(new PaperButton(x + 24, y + 136, buttonWidth, 26,
                Text.literal("СОХРАНИТЬ"), true, button -> {
                    AlbumClient.updatePortfolioText(photoId, titleField.getText(), descriptionField.getText());
                    clickSound();
                    returnToAlbum();
                }));
        addDrawableChild(new PaperButton(x + 32 + buttonWidth, y + 136, buttonWidth, 26,
                Text.literal("ОТМЕНА"), false, button -> {
                    clickSound();
                    returnToAlbum();
                }));
        setInitialFocus(titleField);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // Do not call vanilla's blurred background: it blurs the entire album/world
        // behind this editor. A stable translucent scrim keeps the editor readable.
        context.fill(0, 0, width, height, 0x880B0A08);
        int panelWidth = Math.min(520, width - 24);
        int panelHeight = 212;
        int x = (width - panelWidth) / 2;
        int y = (height - panelHeight) / 2;
        context.fill(x - 5, y - 5, x + panelWidth + 5, y + panelHeight + 5, 0xA6000000);
        context.fill(x, y, x + panelWidth, y + panelHeight, PANEL);
        context.fill(x + 3, y + 3, x + panelWidth - 3, y + panelHeight - 3, PAPER);
        context.fill(x + 3, y + 3, x + panelWidth - 3, y + 7, 0xFFB6533D);
        context.fill(x + 18, y + 34, x + panelWidth - 18, y + 35, 0xFFC69A53);
        String editorTitle = "РЕДАКТИРОВАНИЕ ЛИЧНОГО КАДРА";
        context.drawText(textRenderer, editorTitle, width / 2 - textRenderer.getWidth(editorTitle) / 2,
                y + 12, PANEL, false);
        context.drawText(textRenderer, "Название снимка", x + 24, y + 25, 0xFF72533D, false);
        context.drawText(textRenderer, "Подпись к воспоминанию", x + 24, y + 75, 0xFF72533D, false);
        context.fill(x + 24, y + 124, x + panelWidth - 24, y + 125, 0xFFD9C39A);
        context.drawText(textRenderer, "Можно оставить поля пустыми и изменить их позже.",
                x + 24, y + 174, 0xFF8B7964, false);
        super.render(context, mouseX, mouseY, delta);
    }

    private final class PaperTextFieldWidget extends TextFieldWidget {
        private PaperTextFieldWidget(net.minecraft.client.font.TextRenderer renderer, int x, int y,
                                     int width, int height, Text message) {
            super(renderer, x, y, width, height, message);
            setDrawsBackground(false);
            setEditableColor(0xFF000000);
            setUneditableColor(0xFF30251F);
        }

        @Override
        public void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
            int border = isFocused() ? 0xFFC69A53 : 0xFF8B7964;
            context.fill(getX() - 1, getY() - 1, getX() + width + 1, getY() + height + 1, 0xFF493529);
            context.fill(getX(), getY(), getX() + width, getY() + height, border);
            context.fill(getX() + 1, getY() + 1, getX() + width - 1, getY() + height - 1, 0xFFFFF7E8);
            context.getMatrices().push();
            context.getMatrices().translate(0.0, (height - 8) / 2.0, 0.0);
            super.renderWidget(context, mouseX, mouseY, delta);
            context.getMatrices().pop();
        }
    }

    private final class PaperButton extends ButtonWidget {
        private final boolean primary;

        private PaperButton(int x, int y, int width, int height, Text label, boolean primary, PressAction action) {
            super(x, y, width, height, label, action, DEFAULT_NARRATION_SUPPLIER);
            this.primary = primary;
        }

        @Override
        protected void renderWidget(DrawContext context, int mouseX, int mouseY, float delta) {
            boolean hover = isHovered();
            int face = hover ? 0xFFC69A53 : (primary ? 0xFFB6533D : 0xFFEAD8B8);
            int textColor = primary && !hover ? 0xFFFFF7E8 : 0xFF30251F;
            context.fill(getX(), getY(), getX() + width, getY() + height, 0xFF30251F);
            context.fill(getX() + 2, getY() + 2, getX() + width - 2, getY() + height - 2, face);
            context.fill(getX() + 5, getY() + 4, getX() + 7, getY() + height - 4,
                    primary ? 0xFFFFD47A : 0xFF47786C);
            Text label = getMessage();
            context.drawText(textRenderer, label, getX() + (width - textRenderer.getWidth(label)) / 2,
                    getY() + (height - textRenderer.fontHeight) / 2, textColor, false);
        }
    }

    private void clickSound() {
        if (client != null) client.getSoundManager().play(
                PositionedSoundInstance.master(SoundEvents.UI_BUTTON_CLICK, 1.0f));
    }

    private void returnToAlbum() {
        if (client != null) {
            // Reuse the exact portfolio screen instance so cancel/ESC returns to
            // the same portfolio page and scroll position, not page one.
            client.setScreen(parent);
            AlbumClient.requestSync();
            if (parent instanceof AlbumScreen album) album.photosChanged();
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Handle ESC before Screen's default close behavior so it returns to the album,
        // not directly to the game world.
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            returnToAlbum();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /** Screen.render calls renderBackground from super.render; keep vanilla blur out. */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // The warm panel and translucent scrim are drawn in render() above.
    }

    @Override
    public boolean shouldCloseOnEsc() { return false; }

    @Override
    public boolean shouldPause() { return false; }
}
