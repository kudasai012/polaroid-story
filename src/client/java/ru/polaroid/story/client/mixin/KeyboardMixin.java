package ru.polaroid.story.client.mixin;

import net.minecraft.client.Keyboard;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.PhotoClient;

@Mixin(Keyboard.class)
public abstract class KeyboardMixin {
    @Inject(method = "onKey", at = @At("HEAD"), cancellable = true)
    private void polaroid$closeViewfinderOnEscape(long window, int key, int scanCode, int action, int modifiers,
                                                   CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        // Let the active screen (inventory, crafting, etc.) consume ESC first.
        // Only close the camera mode once the screen stack is back in-world.
        if (window == client.getWindow().getHandle() && client.currentScreen == null
                && key == GLFW.GLFW_KEY_ESCAPE && action == GLFW.GLFW_PRESS
                && PhotoClient.closeOnEscape(client)) {
            ci.cancel();
        }
    }
}
