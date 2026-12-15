package com.github.ae2neichain.client;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.item.ItemStack;

import com.github.ae2neichain.debug.DebugLog;

import appeng.api.storage.data.IAEItemStack;
import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.container.slot.SlotCraftingTerm;
import appeng.container.slot.SlotPatternTerm;
import appeng.helpers.IContainerCraftingPacket;
import codechicken.nei.ItemStackAmount;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/** 客户端：识别 AE2 合成终端 GUI，并读取其 ME 库存视图（GuiMEMonitorable.repo → ItemRepo.list）。 */
public final class MeInventory {

    public static final MeInventory INSTANCE = new MeInventory();

    private static final long MAIN_THREAD_TIMEOUT_MILLIS = 1000;
    private static final long CACHE_IDLE_MILLIS = 1000;

    private static final class Cache {

        final GuiContainer gui;
        final List<IAEItemStack> items;

        Cache(GuiContainer gui, List<IAEItemStack> items) {
            this.gui = gui;
            this.items = items;
        }
    }

    private static volatile Cache cache;
    private static volatile long lastBackgroundRead;

    private static Field repoField;
    private static Field listField;
    private static boolean reflectionFailed;

    private MeInventory() {}

    /** 是否为带真实合成格的 AE2 合成终端（方块终端或 WCT），排除样板终端。 */
    public static boolean isCraftingTerminal(GuiScreen gui) {
        if (!(gui instanceof GuiMEMonitorable)) return false;
        final GuiContainer gc = (GuiContainer) gui;
        if (!(gc.inventorySlots instanceof IContainerCraftingPacket)) return false;
        for (Object slot : gc.inventorySlots.inventorySlots) {
            if (slot instanceof SlotCraftingTerm && !(slot instanceof SlotPatternTerm)) return true;
        }
        return false;
    }

    /**
     * 统计“界面可取用的格子 + ME 网络”的物品数量。
     * <p>
     * 自己统计而不调用 NEI：NEI 2.8.178 删除了 {@code AutoCraftingManager.getInventoryItems}，换成 {@code ItemStackAmount.of(GuiContainer)}，
     * 直接调用任何一个都只能兼容一半版本。格子筛选规则照搬两者（对照 NEI 2.8.178 的 {@code ItemStackAmount.of(GuiContainer)}）；2.8.178
     * 另外计入的 {@code IItemsOutsideSlots} 物品不统计，AE2 终端没有实现这个接口。
     */
    public static ItemStackAmount countItems(GuiContainer gui) {
        final ItemStackAmount amount = new ItemStackAmount();
        // 调用方可能在 NEI 后台线程，异常若穿出会杀死合成链线程；格子统计失败时仍给出 ME 部分
        try {
            for (Object o : gui.inventorySlots.inventorySlots) {
                final Slot slot = (Slot) o;
                if (slot.getHasStack() && !(slot instanceof SlotCrafting) && slot.canTakeStack(gui.mc.thePlayer)) {
                    amount.add(slot.getStack());
                }
            }
        } catch (Exception | LinkageError e) {
            DebugLog.error("统计终端格子物品时出错", e);
        }
        appendNetworkItems(gui, amount);
        return amount;
    }

    /** 把终端中 ME 网络的物品数量累加进 NEI 的库存统计。 */
    public static void appendNetworkItems(GuiContainer gui, ItemStackAmount amount) {
        // 经 Mixin 在 NEI 后台线程里执行，异常若穿出会杀死合成链线程
        try {
            if (amount == null || !isCraftingTerminal(gui)) return;
            for (IAEItemStack ais : snapshot(gui)) {
                final ItemStack is = ais.getItemStack();
                if (is != null && ais.getStackSize() > 0) {
                    is.stackSize = 1;
                    amount.add(is, ais.getStackSize());
                }
            }
        } catch (Exception | LinkageError e) {
            DebugLog.error("把 ME 库存计入 NEI 统计时出错", e);
        }
    }

    /**
     * 取一份 ME 物品列表副本，调用方只读。
     * <p>
     * AE2 的列表迭代器会顺手删除空条目，“读”也是写操作，因此只能在客户端主线程遍历。NEI 后台线程读的是主线程备好的缓存（最多落后 1 tick），
     * 没有缓存时才请主线程代读并等待。
     */
    public static List<IAEItemStack> snapshot(GuiContainer gui) {
        if (Thread.currentThread() == ClientState.mainThread) return copyList(gui);

        lastBackgroundRead = System.currentTimeMillis();
        final Cache current = cache;
        if (current != null && current.gui == gui) return current.items;

        @SuppressWarnings("unchecked")
        final Future<List<IAEItemStack>> task = Minecraft.getMinecraft().func_152343_a(() -> refresh(gui));
        try {
            return task.get(MAIN_THREAD_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            DebugLog.error("读取 AE2 终端 ME 库存失败（主线程未返回结果）", e);
        }
        task.cancel(false);
        return new ArrayList<>();
    }

    /** 后台线程还在读时，每 tick 刷新缓存（此时本 tick 的网络包已处理完）；停读或换界面后丢弃。 */
    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        final Cache current = cache;
        if (event.phase != TickEvent.Phase.END || current == null) return;
        if (Minecraft.getMinecraft().currentScreen != current.gui
                || System.currentTimeMillis() - lastBackgroundRead > CACHE_IDLE_MILLIS) {
            cache = null;
        } else {
            refresh(current.gui);
        }
    }

    private static List<IAEItemStack> refresh(GuiContainer gui) {
        final List<IAEItemStack> items = copyList(gui);
        cache = new Cache(gui, items);
        return items;
    }

    private static List<IAEItemStack> copyList(GuiContainer gui) {
        final List<IAEItemStack> out = new ArrayList<>();
        final Iterable<?> list = repoList(gui);
        if (list == null) return out;
        for (Object o : list) {
            if (o instanceof IAEItemStack) out.add(((IAEItemStack) o).copy());
        }
        return out;
    }

    private static Iterable<?> repoList(GuiContainer gui) {
        if (reflectionFailed) return null;
        try {
            if (repoField == null) {
                repoField = GuiMEMonitorable.class.getDeclaredField("repo");
                repoField.setAccessible(true);
            }
            final Object repo = repoField.get(gui);
            if (repo == null) return null;
            if (listField == null) {
                listField = repo.getClass().getDeclaredField("list");
                listField.setAccessible(true);
            }
            return (Iterable<?>) listField.get(repo);
        } catch (Exception e) {
            reflectionFailed = true;
            DebugLog.error("读取 AE2 终端 ME 库存失败，合成链将看不到 ME 物品", e);
            return null;
        }
    }
}
