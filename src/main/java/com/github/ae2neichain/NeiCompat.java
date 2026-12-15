package com.github.ae2neichain;

import com.github.ae2neichain.debug.DebugLog;

/**
 * 新旧版 NEI 的差异集中在这里判断。
 * <p>
 * NEI 2.8.177 及以前用 {@code AutoCraftingManager.getInventoryItems} 统计界面库存；2.8.178 起删除它，改用
 * {@code ItemStackAmount.of(GuiContainer)}，并新增自动合成限速 {@code CraftRampThrottle}。
 */
public final class NeiCompat {

    /** 两个 Mixin 的注入目标：类名与方法名，参数都是 GuiContainer。 */
    private static final String[][] HOOK_TARGETS = { { "codechicken.nei.ItemStackAmount", "of" },
            { "codechicken.nei.recipe.AutoCraftingManager", "getInventoryItems" } };

    private NeiCompat() {}

    /** NEI 是否会对自动合成限速（2.8.178 起）。 */
    public static boolean throttlesAutocraft() {
        return classExists("codechicken.nei.recipe.CraftRampThrottle");
    }

    /**
     * 检查 ME 库存是否已接入 NEI 的库存统计，结果写入游戏日志。
     * <p>
     * 两个注入都是“找不到目标就跳过”，NEI 以后再改方法名时游戏不会崩，但 ME 物品会悄悄不再算作已有物品；这里把这种情况写成警告，方便玩家反馈时定位。
     */
    public static void checkInventoryHook() {
        // 不能看目标类里有没有合并进来的回调方法：require = 0 时即使没找到注入点，Mixin 也会把回调方法合并进去。只要目标方法存在，注入就会命中
        final ClassLoader loader = NeiCompat.class.getClassLoader();
        for (String[] target : HOOK_TARGETS) {
            try {
                // initialize = false：只加载，不执行静态初始化；GuiContainer 按名字加载，本类在服务端也会用到，不能直接引用客户端类
                Class.forName(target[0], false, loader).getDeclaredMethod(
                        target[1],
                        Class.forName("net.minecraft.client.gui.inventory.GuiContainer", false, loader));
                DebugLog.log("ME 库存已接入 NEI 库存统计: " + target[0] + "." + target[1]);
                return;
            } catch (ReflectiveOperationException | LinkageError e) {
                // 这一版 NEI 没有这个入口，继续看下一个
            }
        }
        DebugLog.LOG.warn("当前 NEI 版本中找不到库存统计入口，ME 合成终端里的合成链将看不到 ME 网络中的物品。请向 AE2 NEI Chain 反馈 NEI 版本号。");
        DebugLog.log("WARN ME 库存未能接入 NEI 库存统计");
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, NeiCompat.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
