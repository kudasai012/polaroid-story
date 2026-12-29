package ru.polaroid.story.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.world.GameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.PocketInventoryAccess;

/** Carries the two pocket cells across respawn and dimension changes. */
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerPocketMixin {
    @Inject(method = "copyFrom", at = @At("TAIL"))
    private void polaroid$copyPockets(ServerPlayerEntity oldPlayer, boolean alive, CallbackInfo ci) {
        ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
        boolean keepInventory = alive || self.getWorld().getGameRules().getBoolean(GameRules.KEEP_INVENTORY)
                || self.isSpectator() || oldPlayer.isSpectator();
        if (!keepInventory) return;
        SimpleInventory from = ((PocketInventoryAccess) oldPlayer).polaroid$getPockets();
        SimpleInventory to = ((PocketInventoryAccess) self).polaroid$getPockets();
        to.clear();
        for (int i = 0; i < from.size(); i++) {
            to.setStack(i, from.getStack(i).copy());
        }
    }
}
