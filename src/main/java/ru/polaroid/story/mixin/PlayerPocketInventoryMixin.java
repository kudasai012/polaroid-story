package ru.polaroid.story.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.nbt.NbtCompound;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.polaroid.story.PocketInventoryAccess;

@Mixin(PlayerEntity.class)
public abstract class PlayerPocketInventoryMixin implements PocketInventoryAccess {
    @Unique private final SimpleInventory polaroid$pockets = new SimpleInventory(2);
    @Unique private static final String POCKETS_NBT = "PolaroidStoryPockets";

    @Override
    public SimpleInventory polaroid$getPockets() {
        return polaroid$pockets;
    }

    @Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
    private void polaroid$savePockets(NbtCompound nbt, CallbackInfo ci) {
        PlayerEntity player = (PlayerEntity) (Object) this;
        nbt.put(POCKETS_NBT, polaroid$pockets.toNbtList(player.getWorld().getRegistryManager()));
    }

    @Inject(method = "readCustomDataFromNbt", at = @At("TAIL"))
    private void polaroid$loadPockets(NbtCompound nbt, CallbackInfo ci) {
        if (!nbt.contains(POCKETS_NBT)) return;
        PlayerEntity player = (PlayerEntity) (Object) this;
        polaroid$pockets.readNbtList(nbt.getList(POCKETS_NBT, 10), player.getWorld().getRegistryManager());
    }
}
