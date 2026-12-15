package com.github.ae2neichain.mixins;

import net.minecraft.client.gui.inventory.GuiContainer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.github.ae2neichain.client.MeInventory;

import codechicken.nei.ItemStackAmount;

/**
 * NEI 2.8.178 起，合成链、合成树、可合成面板和配方提示都通过 {@code ItemStackAmount.of(GuiContainer)} 统计界面库存（取代已删除的
 * {@code AutoCraftingManager.getInventoryItems}），在这里追加 AE2 终端的 ME 网络库存。旧版 NEI 没有这个方法，require = 0 让注入直接跳过。
 */
@Mixin(value = ItemStackAmount.class, remap = false)
public class MixinItemStackAmount {

    @Inject(
            method = "of(Lnet/minecraft/client/gui/inventory/GuiContainer;)Lcodechicken/nei/ItemStackAmount;",
            at = @At("RETURN"),
            require = 0)
    private static void ae2neichain$appendNetworkItems(GuiContainer gui, CallbackInfoReturnable<ItemStackAmount> cir) {
        MeInventory.appendNetworkItems(gui, cir.getReturnValue());
    }
}
