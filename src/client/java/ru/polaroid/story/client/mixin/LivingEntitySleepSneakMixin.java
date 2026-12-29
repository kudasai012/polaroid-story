package ru.polaroid.story.client.mixin;

import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.SleepCutsceneClient;

/**
 * Blocks sneak from being set on ANY entity during sleep cutscene.
 * This prevents the photographer's model from dipping down when Shift is pressed.
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntitySleepSneakMixin {
    @Inject(method = "setSneaking", at = @At("HEAD"), cancellable = true)
    private void polaroid$blockSneakDuringSleepCutscene(boolean sneaking, CallbackInfo ci) {
        if (sneaking && SleepCutsceneClient.isActive()) {
            ci.cancel();
        }
    }
}
