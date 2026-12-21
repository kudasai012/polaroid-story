package ru.polaroid.story.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.PocketInventoryAccess;
import ru.polaroid.story.ModItems;

@Mixin(PlayerScreenHandler.class)
public abstract class PlayerScreenHandlerPocketMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void polaroid$addPocketSlots(PlayerInventory playerInventory, boolean onServer,
                                          PlayerEntity owner, CallbackInfo ci) {
        SimpleInventory pockets = ((PocketInventoryAccess) owner).polaroid$getPockets();
        // A compact two-cell pouch sits to the left of the avatar. Both cells are
        // interchangeable; the player can choose the destination with the cursor.
        ScreenHandlerInvoker invoker = (ScreenHandlerInvoker) this;
        invoker.polaroid$addSlot(new PolaroidPocketSlot(pockets, 0, -50, 91));
        invoker.polaroid$addSlot(new PolaroidPocketSlot(pockets, 1, -28, 91));
    }

    @Inject(method = "quickMove", at = @At("HEAD"), cancellable = true)
    private void polaroid$quickMovePocketItems(PlayerEntity player, int slotIndex,
                                               CallbackInfoReturnable<ItemStack> cir) {
        PlayerScreenHandler handler = (PlayerScreenHandler) (Object) this;
        int pocketStart = handler.slots.size() - 2;
        if (slotIndex < 0 || slotIndex >= handler.slots.size()) return;
        Slot source = handler.getSlot(slotIndex);
        if (!source.hasStack()) return;
        ItemStack original = source.getStack().copy();
        if (slotIndex >= pocketStart) {
            // insertStack mutates its argument and may only accept part of a stack.
            // Moving a copy and then clearing the source used to silently delete the
            // unaccepted remainder when the main inventory was nearly full.
            ItemStack moving = source.getStack().copy();
            int before = moving.getCount();
            player.getInventory().insertStack(moving);
            int moved = before - moving.getCount();
            if (moved > 0) {
                source.getStack().decrement(moved);
                if (source.getStack().isEmpty()) source.setStack(ItemStack.EMPTY);
                source.markDirty();
                cir.setReturnValue(original);
            }
            return;
        }
        for (int i = pocketStart; i < handler.slots.size(); i++) {
            Slot pocket = handler.getSlot(i);
            if (!pocket.hasStack() && pocket.canInsert(source.getStack())) {
                ItemStack one = source.getStack().split(1);
                pocket.setStack(one);
                source.markDirty();
                cir.setReturnValue(original);
                return;
            }
        }
    }

    @Unique
    private static final class PolaroidPocketSlot extends Slot {
        private final int pocketIndex;

        private PolaroidPocketSlot(SimpleInventory inventory, int index, int x, int y) {
            super(inventory, index, x, y);
            this.pocketIndex = index;
        }

        @Override
        public boolean canInsert(ItemStack stack) {
            if (stack.isEmpty()) return false;
            // The two pocket cells are interchangeable: either item may occupy either slot.
            return stack.isOf(ModItems.CAMERA) || stack.isOf(ModItems.ALBUM);
        }

        @Override
        public int getMaxItemCount() {
            return 1;
        }

        @Override
        public int getMaxItemCount(ItemStack stack) {
            return 1;
        }
    }
}
