package ru.polaroid.story.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.SleepCutsceneManager;

/** Prevents mobs (creepers, zombies, skeletons, etc.) from spotting players during the sleep photo scene. */
@Mixin(MobEntity.class)
public abstract class MobEntitySleepStealthMixin {
    @Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
    private void polaroid$ignoreSleepingCouple(LivingEntity target, CallbackInfo ci) {
        if (target instanceof ServerPlayerEntity player
                && SleepCutsceneManager.isParticipant(player.getUuid())) {
            ci.cancel();
        }
    }
}
