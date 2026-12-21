package ru.polaroid.story.client.mixin;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.client.CapturePresentationClient;
import ru.polaroid.story.client.PreviewClient;

@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void polaroid$renderLivePreviewOverChat(DrawContext context, int mouseX, int mouseY,
                                                     float delta, CallbackInfo ci) {
        PreviewClient.renderChatOverlay(context);
        CapturePresentationClient.renderScreenTab(context);
    }
}
