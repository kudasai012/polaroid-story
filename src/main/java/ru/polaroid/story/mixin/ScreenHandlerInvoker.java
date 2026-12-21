package ru.polaroid.story.mixin;

import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ScreenHandler.class)
public interface ScreenHandlerInvoker {
    @Invoker("addSlot")
    Slot polaroid$addSlot(Slot slot);

    @Invoker("insertItem")
    boolean polaroid$insertItem(ItemStack stack, int startIndex, int endIndex, boolean fromLast);
}
