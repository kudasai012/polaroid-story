package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.CreativeInventoryScreen;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Visual pocket frames in creative mode; pocket contents remain owned by PlayerInventory. */
@Mixin(CreativeInventoryScreen.class)
public abstract class CreativePocketFrameMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void polaroid$drawCreativePocketFrames(DrawContext context, int mouseX, int mouseY,
                                                    float delta, CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.interactionManager == null || !client.interactionManager.hasCreativeInventory()) return;
        int left = client.getWindow().getScaledWidth() / 2 - 97;
        int top = client.getWindow().getScaledHeight() / 2 - 110;
        for (int row = 0; row < 2; row++) {
            int sx = left + 8;
            int sy = top + 74 + row * 20;
            context.fill(sx, sy, sx + 18, sy + 18, 0xFF8B8B8B);
            context.fill(sx - 2, sy - 2, sx + 20, sy - 1, 0xFFF0F0F0);
            context.fill(sx - 2, sy - 2, sx - 1, sy + 20, 0xFFF0F0F0);
            context.fill(sx - 2, sy + 19, sx + 20, sy + 20, 0xFF373737);
            context.fill(sx + 19, sy - 2, sx + 20, sy + 20, 0xFF373737);
        }
    }
}
