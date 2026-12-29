package ru.polaroid.story.mixin;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.server.world.SleepManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.polaroid.story.SleepCutsceneManager;

import java.util.List;

/** Defers vanilla night-skipping while the side-by-side sleep cutscene is playing. */
@Mixin(ServerWorld.class)
public abstract class ServerWorldSleepMixin {
    @Redirect(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/world/SleepManager;canResetTime(ILjava/util/List;)Z"
            )
    )
    private boolean polaroid$deferNightSkipDuringCutscene(SleepManager sleepManager, int percentage,
                                                         List<ServerPlayerEntity> players) {
        if (SleepCutsceneManager.isActiveIn((ServerWorld) (Object) this)) {
            return false;
        }
        return sleepManager.canResetTime(percentage, players);
    }
}
