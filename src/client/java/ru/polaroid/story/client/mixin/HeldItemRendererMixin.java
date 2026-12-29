package ru.polaroid.story.client.mixin;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.SelfieArmRenderer;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

/** Generic vanilla items do not render an arm; the selfie camera deliberately does. */
@Mixin(HeldItemRenderer.class)
public abstract class HeldItemRendererMixin {
    @Inject(method = "renderFirstPersonItem", at = @At("HEAD"), cancellable = true)
    private void polaroid$renderSelfieArmAndCamera(AbstractClientPlayerEntity player, float tickDelta,
                                                   float pitch, Hand hand, float swingProgress,
                                                   ItemStack stack, float equipProgress,
                                                   MatrixStack matrices, VertexConsumerProvider vertices,
                                                   int light, CallbackInfo ci) {
        if (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive()) {
            ci.cancel();
            return;
        }
        HeldItemRenderer renderer = (HeldItemRenderer) (Object) this;
        if (SelfieArmRenderer.render(renderer, player, hand, stack, matrices, vertices, light)) {
            ci.cancel();
        }
    }
}
