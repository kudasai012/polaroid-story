package ru.polaroid.story.client.mixin;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.SleepCutsceneClient;

/** Replaces the vanilla flat-on-back sleeping transform with the horizontal side-by-side hug. */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityRendererMixin {
    @Inject(method = "setupTransforms", at = @At("HEAD"), cancellable = true)
    private void polaroid$applySleepHugTransform(LivingEntity entity, MatrixStack matrices,
                                                 float animationProgress, float bodyYaw,
                                                 float tickDelta, float scale, CallbackInfo ci) {
        if (!(entity instanceof AbstractClientPlayerEntity player)) return;
        SleepCutsceneClient.BodyTransform transform = SleepCutsceneClient.computeBodyTransform(player);
        if (transform == null) return;

        // Undo vanilla's sleeping translation so we start cleanly at entity.getLerpedPos(tickDelta).
        if (player.isInPose(EntityPose.SLEEPING)) {
            Direction sleepDir = player.getSleepingDirection();
            if (sleepDir != null) {
                float bedOffset = player.getEyeHeight(EntityPose.STANDING) - 0.1f;
                matrices.translate(sleepDir.getOffsetX() * bedOffset, 0.0, sleepDir.getOffsetZ() * bedOffset);
            }
        }
        Vec3d lerpedPos = player.getLerpedPos(tickDelta);
        Vec3d delta = transform.targetFeetWorld().subtract(lerpedPos);
        matrices.translate(delta.x, delta.y, delta.z);
        matrices.multiply(transform.rotation());
        ci.cancel();
    }
}
