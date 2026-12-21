package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.MinecraftClient;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import ru.polaroid.story.client.PhotoClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(HandledScreen.class)
public abstract class HandledScreenMixin {
    @Shadow @Final protected ScreenHandler handler;
    @Shadow protected int x;
    @Shadow protected int y;

    @Shadow protected abstract void drawBackground(DrawContext context, float delta, int mouseX, int mouseY);
    @Shadow private Slot getSlotAt(double mouseX, double mouseY) { throw new AssertionError(); }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
    private void polaroid$drawInventoryWithoutBlur(DrawContext context, int mouseX, int mouseY,
                                                    float delta, CallbackInfo ci) {
        if (!PhotoClient.isViewfinderActive()) return;
        // Skip Screen's full-frame in-game blur, but keep the inventory/container
        // texture itself, so the live world remains visible and stable behind it.
        drawBackground(context, delta, mouseX, mouseY);
        ci.cancel();
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void polaroid$renderAlbumTabOverInventory(DrawContext context, int mouseX, int mouseY,
                                                       float delta, CallbackInfo ci) {
        // Rendered from ScreenMixin before children/background overlays.
    }

    // Negative-x slots sit outside the vanilla inventory panel, where vanilla can
    // classify the click as outside and throw the cursor stack. Route these two
    // exact hits through the standard ScreenHandler PICKUP action instead.
    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void polaroid$pickupPocketSlot(double mouseX, double mouseY, int button,
                                           CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof InventoryScreen) || !(handler instanceof PlayerScreenHandler)
                || MinecraftClient.getInstance().player == null
                || MinecraftClient.getInstance().interactionManager == null || handler.slots.size() < 2) return;
        int firstPocket = handler.slots.size() - 2;
        for (int i = firstPocket; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            int sx = x + slot.x, sy = y + slot.y;
            if (mouseX >= sx && mouseX < sx + 16 && mouseY >= sy && mouseY < sy + 16) {
                MinecraftClient.getInstance().interactionManager.clickSlot(handler.syncId, slot.id,
                        button, SlotActionType.PICKUP, MinecraftClient.getInstance().player);
                cir.setReturnValue(true);
                return;
            }
        }
    }

    // Keep regular hit testing available to vanilla for rendering/drag bookkeeping.
    @Inject(method = "getSlotAt", at = @At("RETURN"), cancellable = true)
    private void polaroid$includePocketSlotsInHitTest(double mouseX, double mouseY,
                                                       CallbackInfoReturnable<Slot> cir) {
        if (!((Object) this instanceof InventoryScreen) || !(handler instanceof PlayerScreenHandler)
                || cir.getReturnValue() != null || handler.slots.size() < 2) return;
        int firstPocket = handler.slots.size() - 2;
        for (int i = firstPocket; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            int sx = x + slot.x, sy = y + slot.y;
            if (mouseX >= sx && mouseX < sx + 18 && mouseY >= sy && mouseY < sy + 18) {
                cir.setReturnValue(slot);
                return;
            }
        }
    }

    @Inject(method = "isClickOutsideBounds", at = @At("HEAD"), cancellable = true)
    private void polaroid$includePocketSlotsInClickBounds(double mouseX, double mouseY,
                                                          int left, int top, int button,
                                                          org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof InventoryScreen) || !(handler instanceof PlayerScreenHandler)
                || handler.slots.size() < 2) return;
        int firstPocket = handler.slots.size() - 2;
        for (int i = firstPocket; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            int sx = x + slot.x, sy = y + slot.y;
            if (mouseX >= sx && mouseX < sx + 18 && mouseY >= sy && mouseY < sy + 18) {
                cir.setReturnValue(false);
                return;
            }
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void polaroid$drawVanillaPocketCells(DrawContext context, int mouseX, int mouseY,
                                                  float delta, CallbackInfo ci) {
        if (!((Object) this instanceof InventoryScreen) || !(handler instanceof PlayerScreenHandler)
                || handler.slots.size() < 2) return;
        for (int i = handler.slots.size() - 2; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            int sx = x + slot.x, sy = y + slot.y;
            // The exact vanilla slot sprite and standard item rendering only:
            // no custom frame, caption, colors, or additional cells.
            context.drawGuiTexture(Identifier.ofVanilla("container/slot"), sx, sy, 18, 18);
            if (slot.hasStack()) {
                context.drawItemInSlot(MinecraftClient.getInstance().textRenderer,
                        slot.getStack(), sx + 1, sy + 1);
            }
        }
    }
}
