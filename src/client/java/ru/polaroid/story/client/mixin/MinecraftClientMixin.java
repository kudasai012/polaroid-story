package ru.polaroid.story.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.CapturePresentationClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void polaroid$blockInventoryDuringPhotoMode(Screen screen, CallbackInfo ci) {
        if (screen instanceof InventoryScreen && PhotoClient.isViewfinderActive()) {
            CapturePresentationClient.showStatus("Инвентарь недоступен в режиме камеры", 0xFFFFD47A);
            ci.cancel();
        }
        if (screen != null && (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive())) {
            ci.cancel();
        }
    }

    @Inject(method = "isPaused", at = @At("HEAD"), cancellable = true)
    private void polaroid$neverPauseCameraWorld(CallbackInfoReturnable<Boolean> cir) {
        MinecraftClient client = (MinecraftClient) (Object) this;
        if ((PhotoClient.isViewfinderActive() && client.currentScreen != null)
                || StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "handleInputEvents", at = @At("HEAD"), cancellable = true)
    private void polaroid$handleViewfinderInput(CallbackInfo ci) {
        MinecraftClient client = (MinecraftClient) (Object) this;
        if (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive()) {
            // Drain all normal gameplay inputs during the cinematic.
            ci.cancel();
            return;
        }
        if (PhotoClient.handleInput(client)) ci.cancel();
    }
}
