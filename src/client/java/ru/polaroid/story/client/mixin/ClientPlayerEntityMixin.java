package ru.polaroid.story.client.mixin;

import net.minecraft.client.network.ClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

/** Keeps the local photographer fixed without cancelling vanilla tick/packets. */
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {
    @Inject(
            method = "tickMovement",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/input/Input;tick(ZF)V",
                    shift = At.Shift.AFTER
            )
    )
    private void polaroid$freezeFreshInput(CallbackInfo ci) {
        PhotoClient.freezePhotographer((ClientPlayerEntity) (Object) this);
        StoryCutsceneClient.freezeLocalPlayer((ClientPlayerEntity) (Object) this);
    }

    @Inject(method = "tickMovement", at = @At("RETURN"))
    private void polaroid$pinBeforeMovementPacket(CallbackInfo ci) {
        PhotoClient.pinPhotographer((ClientPlayerEntity) (Object) this);
        StoryCutsceneClient.freezeLocalPlayer((ClientPlayerEntity) (Object) this);
    }

    @Inject(method = "dropSelectedItem(Z)Z", at = @At("HEAD"), cancellable = true)
    private void polaroid$blockDropDuringCutscene(boolean dropEntireStack, CallbackInfoReturnable<Boolean> cir) {
        // Never send a drop packet while the cutscene is running.
        if (StoryCutsceneClient.isActive() || SleepCutsceneClient.isActive()) {
            cir.setReturnValue(false);
        }
    }

    /**
     * Clears any local sneak state while the sleep cutscene is active so the photographer
     * cannot appear crouched in the cutscene. Runs every tick to fully prevent sneak.
     */
    @Inject(method = "tick", at = @At("TAIL"))
    private void polaroid$clearSneakDuringSleepCutscene(CallbackInfo ci) {
        if (SleepCutsceneClient.isActive()) {
            ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
            if (self.isSneaking()) {
                self.setSneaking(false);
            }
        }
    }
}
