package dev.adrian.chestindex.mixin.client;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
//? if >=26.4 {
/*import net.minecraft.client.gui.components.inventory.SlotWidget;
import org.spongepowered.asm.mixin.gen.Invoker;
*///?}

@Mixin(AbstractContainerScreen.class)
public interface ContainerScreenAccessor {
    //? if >=26.4 {
    /*@Invoker("getHoveredSlot")
    SlotWidget chestindex$hoveredSlotWidget();
    *///?} else {
    @Accessor("hoveredSlot")
    Slot chestindex$hoveredSlot();
    //?}

    @Accessor("leftPos")
    int chestindex$leftPos();

    @Accessor("topPos")
    int chestindex$topPos();

    @Accessor("imageWidth")
    int chestindex$imageWidth();
}
