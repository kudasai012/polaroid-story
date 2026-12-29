package ru.polaroid.story.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;

@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void polaroid$applyOpticalZoom(Camera camera, float tickDelta, boolean changingFov,
                                           CallbackInfoReturnable<Double> cir) {
        if (PhotoClient.isViewfinderActive()) {
            cir.setReturnValue(PhotoClient.applyZoomToFov(cir.getReturnValue()));
        } else if (SleepCutsceneClient.isPhotoPhase()) {
            cir.setReturnValue(SleepCutsceneClient.applyZoomToFov(cir.getReturnValue()));
        }
    }

    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/hud/InGameHud;render(Lnet/minecraft/client/gui/DrawContext;Lnet/minecraft/client/render/RenderTickCounter;)V"
            )
    )
    private void polaroid$captureWorldBeforeHud(RenderTickCounter tickCounter, boolean tick, CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        PhotoClient.afterWorldRender(client);
        SleepCutsceneClient.afterWorldRender(client);
    }
}
