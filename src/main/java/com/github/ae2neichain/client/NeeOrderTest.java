package com.github.ae2neichain.client;

import java.nio.ByteBuffer;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;

import org.lwjgl.input.Keyboard;

import com.github.ae2neichain.debug.DebugLog;
import com.github.ae2neichain.debug.TestScenario;

import appeng.client.gui.implementations.GuiCraftAmount;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiOverlayButton;
import codechicken.nei.recipe.GuiRecipeButton;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * 调试自测 NEE_ORDER：在 ME 合成终端里打开木棍的配方界面，按住 NEE 的“下单”键（默认左 Ctrl）点击配方旁的合成按钮，应当弹出 AE2 的下单数量界面。
 */
public final class NeeOrderTest {

    public static final NeeOrderTest INSTANCE = new NeeOrderTest();

    /** 小于 0 表示未在运行。 */
    private int ticks = -1;
    private boolean clicked;
    private List<GuiRecipeButton> buttons;

    private NeeOrderTest() {}

    void start() {
        ticks = 0;
        clicked = false;
        buttons = null;
        GuiCraftingRecipe.openRecipeGui("item", new ItemStack(Items.stick));
    }

    /** 只记下按钮列表的引用，之后 mod 对列表的替换仍能看到。 */
    @SubscribeEvent
    public void onRecipeButtons(GuiRecipeButton.UpdateRecipeButtonsEvent.Post event) {
        if (ticks >= 0 && !clicked && buttons == null && terminalButton(event.buttonList) != null) {
            buttons = event.buttonList;
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || ticks < 0) return;
        ticks++;
        try {
            if (!clicked) {
                if (ticks >= 20) click();
            } else if (Minecraft.getMinecraft().currentScreen instanceof GuiCraftAmount) {
                finish(true, "弹出下单数量界面");
            } else if (ticks > 100) {
                finish(false, "没有弹出下单数量界面，当前界面: " + Minecraft.getMinecraft().currentScreen);
            }
        } catch (Throwable t) {
            DebugLog.error("CHAINTEST " + TestScenario.NEE_ORDER, t);
            finish(false, t.toString());
        }
    }

    private void click() throws ReflectiveOperationException {
        final GuiOverlayButton button = terminalButton(buttons);
        if (button == null) {
            finish(false, "配方界面里没有合成终端的合成按钮");
            return;
        }
        DebugLog.log("CHAINTEST 点击按钮 " + button.getClass().getName());
        clicked = true;
        holdKey(Keyboard.KEY_LCONTROL, true);
        try {
            if (!Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)) throw new IllegalStateException("无法模拟按键");
            button.mouseReleased(button.xPosition + 1, button.yPosition + 1);
        } finally {
            holdKey(Keyboard.KEY_LCONTROL, false);
        }
    }

    private static GuiOverlayButton terminalButton(List<GuiRecipeButton> list) {
        if (list == null) return null;
        for (GuiRecipeButton button : list) {
            if (!(button instanceof GuiOverlayButton)) continue;
            final GuiOverlayButton overlay = (GuiOverlayButton) button;
            if (overlay.firstGui != null && overlay.handlerRef
                    .getOverlayHandler(overlay.firstGui) instanceof ChainAwareTerminalOverlayHandler) {
                return overlay;
            }
        }
        return null;
    }

    /** lwjgl3ify 的按键状态按 SDL 扫描码存放，直接改写它来模拟按住。 */
    private static void holdKey(int key, boolean down) throws ReflectiveOperationException {
        final ByteBuffer pressed = (ByteBuffer) Class.forName("org.lwjglx.input.Keyboard")
                .getField("sdlKeyPressedArray").get(null);
        final int code = (Integer) Class.forName("org.lwjglx.input.KeyCodes")
                .getMethod("lwjglToSdlScancode", int.class).invoke(null, key);
        pressed.put(code, (byte) (down ? 1 : 0));
    }

    private void finish(boolean pass, String detail) {
        ticks = -1;
        buttons = null;
        DebugLog.log("AUTOTEST RESULT " + (pass ? "PASS " : "FAIL ") + TestScenario.NEE_ORDER + " " + detail);
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null) mc.thePlayer.closeScreen();
        AutoTest.INSTANCE.onChainTestFinished();
    }
}
