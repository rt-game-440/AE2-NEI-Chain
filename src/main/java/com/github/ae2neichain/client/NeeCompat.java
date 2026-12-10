package com.github.ae2neichain.client;

import java.util.List;

import com.github.vfyjxf.nee.nei.NEECraftingTerminalHandler;
import com.github.vfyjxf.nee.nei.NEETerminalOverlayButton;

import codechicken.nei.api.IOverlayHandler;
import codechicken.nei.recipe.GuiOverlayButton;
import codechicken.nei.recipe.GuiRecipeButton;

/** 引用 NotEnoughEnergistics 类的代码都放在这里：NEE 是可选依赖，没装时本类不会被加载。 */
final class NeeCompat {

    private NeeCompat() {}

    /**
     * NEE 只给自己的 overlay handler 换上可下单（Ctrl／Alt 点击）的按钮，认不出我们的包装类，这里替它换上。 handler 从按钮上取而不是从事件上取：旧版 NEI（如
     * 2.8.130）的事件没有 handlerRef。
     */
    static void restoreOrderButtons(List<GuiRecipeButton> buttons) {
        for (int i = 0; i < buttons.size(); i++) {
            if (buttons.get(i).getClass() != GuiOverlayButton.class) continue;
            final GuiOverlayButton button = (GuiOverlayButton) buttons.get(i);
            if (button.firstGui == null) continue;
            final IOverlayHandler handler = button.handlerRef.getOverlayHandler(button.firstGui);
            if (handler instanceof ChainAwareTerminalOverlayHandler
                    && ((ChainAwareTerminalOverlayHandler) handler).delegate instanceof NEECraftingTerminalHandler) {
                buttons.set(i, new NEETerminalOverlayButton(button));
            }
        }
    }
}
