package ru.polaroid.story.client.mixin;

import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

@Mixin(EntityRenderer.class)
public abstract class EntityNameTagMixin {
    @Inject(method = "hasLabel", at = @At("HEAD"), cancellable = true)
    private void polaroid$hideNamesDuringCutscene(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive()) {
            cir.setReturnValue(false);
        }
    }
}
