package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.PolaroidPocketSlot;
import ru.polaroid.story.client.PhotoClient;

@Mixin(HandledScreen.class)
public abstract class HandledScreenMixin {
    @Shadow @Final protected ScreenHandler handler;
    @Shadow protected int x;
    @Shadow protected int y;

    @Shadow protected abstract void drawBackground(DrawContext context, float delta, int mouseX, int mouseY);

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
    private void polaroid$drawInventoryWithoutBlur(DrawContext context, int mouseX, int mouseY,
                                                    float delta, CallbackInfo ci) {
        if (!PhotoClient.isViewfinderActive()) return;
        // Skip Screen's full-frame in-game blur, but keep the inventory/container
        // texture itself, so the live world remains visible and stable behind it.
        drawBackground(context, delta, mouseX, mouseY);
        polaroid$drawPocketSlotFrames(context);
        ci.cancel();
    }

    @Inject(method = "renderBackground", at = @At("RETURN"))
    private void polaroid$drawPocketSlotBackgrounds(DrawContext context, int mouseX, int mouseY,
                                                     float delta, CallbackInfo ci) {
        polaroid$drawPocketSlotFrames(context);
    }

    /**
     * Draws the vanilla 18x18 slot sprite for the two pocket slots before vanilla
     * draws their items. The normal inventory texture has no frames in that strip,
     * so this restores the exact vanilla slot look without any custom art.
     */
    @Unique
    private void polaroid$drawPocketSlotFrames(DrawContext context) {
        if (!((Object) this instanceof InventoryScreen) || !(handler instanceof PlayerScreenHandler)) return;
        for (Slot slot : handler.slots) {
            if (!(slot instanceof PolaroidPocketSlot) || !slot.isEnabled()) continue;
            // Same offset as the baked frames in inventory.png: slot.x/y is the
            // 16x16 item area, the frame starts one pixel up and to the left.
            context.drawGuiTexture(Identifier.ofVanilla("container/slot"),
                    x + slot.x - 1, y + slot.y - 1, 18, 18);
        }
    }
}
