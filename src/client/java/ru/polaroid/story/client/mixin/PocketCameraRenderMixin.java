package ru.polaroid.story.client.mixin;

import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.entity.feature.FeatureRendererContext;
import net.minecraft.client.render.entity.feature.FeatureRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.PocketCameraBackpackFeature;
import ru.polaroid.story.client.SleepCameraFeature;

/** Registers the backpack as a real player-render feature, inside body-yaw transforms. */
@Mixin(PlayerEntityRenderer.class)
public abstract class PocketCameraRenderMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void polaroid$registerBackpackFeature(EntityRendererFactory.Context context,
                                                   boolean slim, CallbackInfo ci) {
        @SuppressWarnings("unchecked")
        FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>> renderer =
                (FeatureRendererContext<AbstractClientPlayerEntity, PlayerEntityModel<AbstractClientPlayerEntity>>) (Object) this;
        ((LivingEntityRendererInvoker) (Object) this).polaroid$addFeature(
                new PocketCameraBackpackFeature(renderer));
        ((LivingEntityRendererInvoker) (Object) this).polaroid$addFeature(
                new SleepCameraFeature(renderer));
    }
}
