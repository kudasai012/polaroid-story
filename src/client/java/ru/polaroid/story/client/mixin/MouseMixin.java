package ru.polaroid.story.client.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.network.ClientPlayerEntity;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.CapturePresentationClient;
import ru.polaroid.story.client.PhotoClient;
import ru.polaroid.story.client.SleepCutsceneClient;
import ru.polaroid.story.client.StoryCutsceneClient;

@Mixin(Mouse.class)
public abstract class MouseMixin {
    @Redirect(
            method = "updateMouse",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/network/ClientPlayerEntity;changeLookDirection(DD)V"
            )
    )
    private void polaroid$rotateLensInsteadOfPlayer(ClientPlayerEntity player,
                                                     double cursorDeltaX, double cursorDeltaY) {
        if (StoryCutsceneClient.isActive()) return;
        if (SleepCutsceneClient.rotateCamera(player, cursorDeltaX, cursorDeltaY)) return;
        if (!PhotoClient.rotateCamera(player, cursorDeltaX, cursorDeltaY)) {
            player.changeLookDirection(cursorDeltaX, cursorDeltaY);
        }
    }

    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void polaroid$openAlbumFromPocketTab(long window, int button, int action, int modifiers,
                                                  CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (StoryCutsceneClient.isActive()) {
            ci.cancel();
            return;
        }
        if (SleepCutsceneClient.isActive()) {
            if (window == client.getWindow().getHandle() && button == GLFW.GLFW_MOUSE_BUTTON_1
                    && action == GLFW.GLFW_PRESS) {
                SleepCutsceneClient.handleShutterClick();
            }
            ci.cancel();
            return;
        }
        if (window != client.getWindow().getHandle() || button != GLFW.GLFW_MOUSE_BUTTON_1
                || action != GLFW.GLFW_PRESS) return;
        double x = client.mouse.getX() * client.getWindow().getScaledWidth() / client.getWindow().getWidth();
        double y = client.mouse.getY() * client.getWindow().getScaledHeight() / client.getWindow().getHeight();
        if (CapturePresentationClient.handleAlbumClick(client, x, y)) ci.cancel();
    }

    @Inject(method = "onMouseScroll", at = @At("HEAD"), cancellable = true)
    private void polaroid$blockScrollDuringCutscene(long window, double horizontal, double vertical, CallbackInfo ci) {
        if (StoryCutsceneClient.isActive()) {
            // No hotbar cycling with the wheel while the intro cinematic plays.
            ci.cancel();
            return;
        }
        if (SleepCutsceneClient.isActive()) {
            SleepCutsceneClient.handleMouseScroll(vertical);
            ci.cancel();
        }
    }

    @Inject(method = "onMouseScroll", at = @At("HEAD"), cancellable = true)
    private void polaroid$keepCameraHandSelected(long window, double horizontal, double vertical, CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (window != client.getWindow().getHandle() || !PhotoClient.isViewfinderActive()) return;
        // Keep the wheel available to chat/inventory; in-world, it controls lens zoom.
        if (client.currentScreen == null && PhotoClient.adjustZoom(vertical)) ci.cancel();
    }
}
