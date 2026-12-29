package ru.polaroid.story.client.mixin;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Text inputs use crisp ink; the default widget adds a fuzzy drop shadow. */
@Mixin(TextFieldWidget.class)
public abstract class TextFieldWidgetMixin {
    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Ljava/lang/String;III)I"))
    private int polaroid$drawPlainString(DrawContext context, TextRenderer renderer, String text,
                                         int x, int y, int color) {
        return context.drawText(renderer, text, x, y, color, false);
    }

    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/OrderedText;III)I"))
    private int polaroid$drawPlainOrderedText(DrawContext context, TextRenderer renderer, OrderedText text,
                                              int x, int y, int color) {
        return context.drawText(renderer, text, x, y, color, false);
    }

    @Redirect(method = "renderWidget", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/Text;III)I"))
    private int polaroid$drawPlainText(DrawContext context, TextRenderer renderer, Text text,
                                       int x, int y, int color) {
        return context.drawText(renderer, text, x, y, color, false);
    }
}
