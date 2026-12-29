package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.CapturePresentationClient;
import ru.polaroid.story.client.CutsceneCinematicClient;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.PreviewClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

@Mixin(InGameHud.class)
public abstract class InGameHudMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void polaroid$renderViewfinder(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        PhotoClient.renderOverlay(context);
        SleepCutsceneClient.renderOverlay(context);
        PreviewClient.renderOverlay(context);
        CapturePresentationClient.render(context);
        CutsceneCinematicClient.renderOverlay(context);
    }

    @Inject(method = "renderMainHud", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideMainHud(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() || StoryCutsceneClient.shouldHideHud()
                || SleepCutsceneClient.shouldHideHud() || CutsceneCinematicClient.shouldHideHud()) ci.cancel();
    }

    @Inject(method = "renderCrosshair", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideCrosshair(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() || StoryCutsceneClient.shouldHideHud()
                || SleepCutsceneClient.shouldHideHud() || CutsceneCinematicClient.shouldHideHud()) ci.cancel();
    }

    @Inject(method = "renderExperienceLevel", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideExperienceLevel(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() || StoryCutsceneClient.shouldHideHud()
                || SleepCutsceneClient.shouldHideHud() || CutsceneCinematicClient.shouldHideHud()) ci.cancel();
    }

    @Inject(method = "renderSpyglassOverlay", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideSpyglassOverlay(DrawContext context, float scale, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() || StoryCutsceneClient.shouldHideHud()
                || SleepCutsceneClient.shouldHideHud() || CutsceneCinematicClient.shouldHideHud()) ci.cancel();
    }

    @Inject(method = "renderSleepOverlay", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideSleepDarkness(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (SleepCutsceneClient.isActive()) ci.cancel();
    }

    @Inject(method = "renderVignetteOverlay", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideVignetteDuringSleep(DrawContext context, net.minecraft.entity.Entity entity, CallbackInfo ci) {
        if (SleepCutsceneClient.isActive()) ci.cancel();
    }

    @Inject(method = "renderHotbar", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideHotbarDuringSleep(DrawContext context, RenderTickCounter tickCounter, CallbackInfo ci) {
        if (SleepCutsceneClient.shouldHideHud() || PhotoClient.isViewfinderActive()
                || StoryCutsceneClient.shouldHideHud() || CutsceneCinematicClient.shouldHideHud()) ci.cancel();
    }
}
