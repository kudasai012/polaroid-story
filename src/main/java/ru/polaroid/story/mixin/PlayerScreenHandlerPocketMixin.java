package ru.polaroid.story.mixin;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.polaroid.story.PocketInventoryAccess;
import ru.polaroid.story.PolaroidPocketSlot;

@Mixin(PlayerScreenHandler.class)
public abstract class PlayerScreenHandlerPocketMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void polaroid$addPocketSlots(PlayerInventory playerInventory, boolean onServer,
                                          PlayerEntity owner, CallbackInfo ci) {
        SimpleInventory pockets = ((PocketInventoryAccess) owner).polaroid$getPockets();
        // Two ordinary-looking cells inside the vanilla inventory panel: they use
        // the empty strip between the player preview and the crafting grid, so
        // vanilla hit-testing, drag splitting, number-key swaps and click bounds
        // work without any custom click routing.
        ScreenHandlerInvoker invoker = (ScreenHandlerInvoker) this;
        invoker.polaroid$addSlot(new PolaroidPocketSlot(pockets, 0, 77, 8));
        invoker.polaroid$addSlot(new PolaroidPocketSlot(pockets, 1, 77, 26));
    }

    @Inject(method = "quickMove", at = @At("HEAD"), cancellable = true)
    private void polaroid$quickMovePocketItems(PlayerEntity player, int slotIndex,
                                               CallbackInfoReturnable<ItemStack> cir) {
        PlayerScreenHandler handler = (PlayerScreenHandler) (Object) this;
        int pocketStart = handler.slots.size() - 2;
        if (slotIndex < 0 || slotIndex >= handler.slots.size()) return;
        Slot source = handler.getSlot(slotIndex);
        if (!source.hasStack()) return;

        if (source instanceof PolaroidPocketSlot) {
            // Shift-clicking out of a pocket moves the stack into the normal
            // main-inventory / hotbar range. insertItem mutates the argument and
            // only removes what was actually accepted, so a full inventory never
            // deletes the remainder.
            ItemStack original = source.getStack().copy();
            ItemStack moving = source.getStack();
            boolean moved = ((ScreenHandlerInvoker) this).polaroid$insertItem(moving, 9, 45, false);
            if (!moved && moving.getCount() == original.getCount()) {
                cir.setReturnValue(ItemStack.EMPTY);
                return;
            }
            if (moving.isEmpty()) source.setStack(ItemStack.EMPTY);
            else source.markDirty();
            source.onTakeItem(player, moving);
            cir.setReturnValue(original);
            return;
        }

        // Shift-clicking camera/album from the inventory fills a free pocket
        // first (same one-cell size as manual placement); the remainder, if any,
        // continues into the ordinary target range vanilla would have used.
        ItemStack stack = source.getStack();
        ItemStack original = stack.copy();
        boolean filled = false;
        for (int i = pocketStart; i < handler.slots.size() && !stack.isEmpty(); i++) {
            Slot pocket = handler.getSlot(i);
            if (pocket instanceof PolaroidPocketSlot && !pocket.hasStack() && pocket.canInsert(stack)) {
                pocket.setStack(stack.split(1));
                filled = true;
            }
        }
        if (!filled) return;
        if (slotIndex == 0) source.onQuickTransfer(stack, original);
        if (stack.isEmpty()) {
            source.setStack(ItemStack.EMPTY);
        } else {
            // Mirror vanilla PlayerScreenHandler.quickMove: a main-inventory
            // slot moves into the hotbar and vice versa. insertItem is not safe
            // when the destination range contains the source slot itself.
            int start;
            int end;
            if (slotIndex >= 9 && slotIndex < 36) {
                start = 36;
                end = 45;
            } else if (slotIndex >= 36 && slotIndex < 45) {
                start = 9;
                end = 36;
            } else {
                start = 9;
                end = 45;
            }
            ((ScreenHandlerInvoker) this).polaroid$insertItem(stack, start, end, false);
            if (stack.isEmpty()) source.setStack(ItemStack.EMPTY);
            else source.markDirty();
        }
        source.onTakeItem(player, stack);
        cir.setReturnValue(original);
    }
}
