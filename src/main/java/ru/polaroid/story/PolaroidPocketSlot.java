package ru.polaroid.story;

import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.Slot;

/**
 * One of the two ordinary-looking pocket cells inside the vanilla player
 * inventory panel. It is a plain {@link Slot} so vanilla hit-testing, drag
 * splitting, number-key swaps and click-outside handling work unchanged.
 */
public final class PolaroidPocketSlot extends Slot {
    public PolaroidPocketSlot(SimpleInventory inventory, int index, int x, int y) {
        super(inventory, index, x, y);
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
