package ru.polaroid.story.mixin;

import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.SleepCutsceneManager;
import ru.polaroid.story.StoryCampaign;

@Mixin(LivingEntity.class)
public abstract class LivingEntityCutsceneMixin {
    @Inject(method = "damage", at = @At("HEAD"), cancellable = true)
    private void polaroid$protectDuringCutscenes(DamageSource source, float amount,
                                                 CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof ServerPlayerEntity player)) return;

        // Full invulnerability while sleeping together in the photo cutscene (even outdoors next to mobs).
        if (SleepCutsceneManager.isParticipant(player.getUuid())) {
            if (!source.isOf(DamageTypes.OUT_OF_WORLD) && !source.isOf(DamageTypes.GENERIC_KILL)) {
                cir.setReturnValue(false);
                return;
            }
        }

        if (!StoryCampaign.isCameraCutsceneActive()) return;
        // Prevent magma/hot-floor and general scene damage during scripted intro cutscene.
        if (source.isOf(DamageTypes.HOT_FLOOR) || source.isOf(DamageTypes.IN_FIRE)
                || source.isOf(DamageTypes.CACTUS) || source.isOf(DamageTypes.SWEET_BERRY_BUSH)
                || source.isOf(DamageTypes.STALAGMITE) || source.isOf(DamageTypes.FALL)) {
            cir.setReturnValue(false);
        }
    }
}
