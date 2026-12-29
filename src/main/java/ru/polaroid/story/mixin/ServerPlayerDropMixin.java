package ru.polaroid.story.mixin;

import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.ModItems;
import ru.polaroid.story.StoryCampaign;

/** Hard server-side guard: the story camera and album never fall out of the inventory during the cutscene. */
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerDropMixin {
    @Inject(method = "dropSelectedItem(Z)Z", at = @At("HEAD"), cancellable = true)
    private void polaroid$blockStoryItemDrop(boolean dropEntireStack, CallbackInfoReturnable<Boolean> cir) {
        if (!StoryCampaign.isStoryItemDropLocked()) return;
        ServerPlayerEntity player = (ServerPlayerEntity) (Object) this;
        ItemStack stack = player.getInventory().getStack(player.getInventory().selectedSlot);
        if (stack.isOf(ModItems.CAMERA) || stack.isOf(ModItems.ALBUM)) {
            cir.setReturnValue(false);
        }
    }
}
