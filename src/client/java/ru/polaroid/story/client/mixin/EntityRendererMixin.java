package ru.polaroid.story.client.mixin;

import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;

/** Keeps world-space name tags out of the clean post-world/pre-HUD photo frame. */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
    @Inject(method = "renderLabelIfPresent", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideLabelInPhoto(Entity entity, Text text, MatrixStack matrices,
                                           VertexConsumerProvider vertices, int light,
                                           float tickDelta, CallbackInfo ci) {
        if (PhotoClient.isViewfinderActive() || SleepCutsceneClient.isActive()) ci.cancel();
    }
}
