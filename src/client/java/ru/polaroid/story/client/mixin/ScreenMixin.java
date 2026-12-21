package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.client.PhotoClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.CapturePresentationClient;

@Mixin(Screen.class)
public abstract class ScreenMixin {
    @Inject(method = "renderInGameBackground", at = @At("HEAD"), cancellable = true)
    private void polaroid$keepWorldVisibleBehindCameraInventory(DrawContext context, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() && (Object) this instanceof HandledScreen<?>) {
            // Keep HandledScreen's own inventory texture render, but skip only the
            // full-screen panorama/blur layer that made the live camera world vanish.
            ci.cancel();
        }
    }

    @Inject(method = "shouldPause", at = @At("HEAD"), cancellable = true)
    private void polaroid$keepWorldTickingDuringCameraInventory(CallbackInfoReturnable<Boolean> cir) {
        if (PhotoClient.isViewfinderActive() && (Object) this instanceof HandledScreen<?>) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void polaroid$renderAlbumTabOnBaseScreen(DrawContext context, int mouseX, int mouseY,
                                                      float delta, CallbackInfo ci) {
        CapturePresentationClient.renderScreenTab(context);
    }
}
