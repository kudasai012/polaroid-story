package ru.polaroid.story.client.mixin;

import net.minecraft.client.render.Camera;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

/** Keeps the local world body visible while the first-person selfie arm pass runs. */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {
    @Redirect(
            method = "render",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/Camera;isThirdPerson()Z")
    )
    private boolean polaroid$renderSelfieBody(Camera camera) {
        return camera.isThirdPerson()
                || (PhotoClient.isViewfinderActive()
                    && net.minecraft.client.MinecraftClient.getInstance().currentScreen == null)
                || StoryCutsceneClient.isActive()
                || SleepCutsceneClient.isActive();
    }
}
