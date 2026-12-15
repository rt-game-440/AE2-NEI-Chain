package com.github.ae2neichain.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;

import com.github.ae2neichain.debug.DebugLog;
import com.github.ae2neichain.debug.TestScenario;

import codechicken.nei.ItemStackSet;
import codechicken.nei.NEIClientUtils;
import codechicken.nei.PositionedStack;
import codechicken.nei.bookmark.BookmarkItem;
import codechicken.nei.bookmark.BookmarkItem.BookmarkItemType;
import codechicken.nei.recipe.AutoCraftingManager;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.Recipe;
import codechicken.nei.recipe.Recipe.RecipeIngredient;
import codechicken.nei.recipe.chain.RecipeChainMath;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * 调试自测：收到服务端 PacketRunChainTest 后，在下一次打开的合成终端中以 NEI 合成链 API 执行该场景（见 TestScenario）的合成链（等同于在书签组上按
 * Ctrl+Shift+合成键），结束后关闭界面并请求服务端输出 report。
 * <p>
 * 服务端没装本 mod 时（联机验收）由 AutoTest 直接调用 arm：此时合成链应当什么都不做，只要求过程中没有掉线。
 */
public final class ChainTestRunner {

    public static final ChainTestRunner INSTANCE = new ChainTestRunner();
    private static final long TARGET_STICKS = 16;
    private static final long TARGET_PLATES = 4;
    private static final long TARGET_SCREWS = 8;

    private TestScenario scenario;

    private boolean armed;
    private boolean running;
    private int armedTicks;
    private int openTicks;
    private int runTicks;
    private int idleTicks;

    private ChainTestRunner() {}

    public void arm(TestScenario next) {
        scenario = next;
        armed = true;
        running = false;
        armedTicks = openTicks = runTicks = idleTicks = 0;
        DebugLog.log("CHAINTEST armed " + next);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || (!armed && !running)) return;
        final Minecraft mc = Minecraft.getMinecraft();

        if (armed) {
            if (++armedTicks > 1200) {
                armed = false;
                fail("60 秒内没有打开合成终端", null);
                return;
            }
            if (MeInventory.isCraftingTerminal(mc.currentScreen)) {
                if (++openTicks >= 40) {
                    armed = false;
                    start((GuiContainer) mc.currentScreen);
                }
            } else {
                openTicks = 0;
            }
            return;
        }

        runTicks++;
        if (AutoCraftingManager.processing()) {
            idleTicks = 0;
        } else if (++idleTicks >= 20 || runTicks > 2400) {
            running = false;
            DebugLog.log("CHAINTEST finished after " + runTicks + " ticks");
            if (mc.thePlayer != null) {
                mc.thePlayer.closeScreen();
                if (ClientState.serverSupported) {
                    mc.thePlayer.sendChatMessage("/ae2neichain report final " + scenario);
                } else {
                    DebugLog.log("AUTOTEST RESULT PASS " + scenario + " 服务端未装本 mod：发起合成链后仍在线");
                }
            }
            AutoTest.INSTANCE.onChainTestFinished();
        }
    }

    private void start(GuiContainer gui) {
        try {
            simulatePlayerInput();
            if (scenario == TestScenario.NEE_ORDER) {
                NeeOrderTest.INSTANCE.start();
                return;
            }
            final List<BookmarkItem> items = scenario.usesTools() ? toolChain() : woodChain();
            if (items == null) return;
            logInventory(gui);
            AutoCraftingManager.runProcessing(RecipeChainMath.of(items, Collections.emptySet()));
            running = true;
            runTicks = idleTicks = 0;
        } catch (Throwable t) {
            fail("启动异常", t);
        }
    }

    /** 记录开始瞬间客户端看到的背包与库存统计：合成链“什么都没做”时据此区分是没同步到还是没认出来。 */
    private static void logInventory(GuiContainer gui) {
        final StringBuilder bag = new StringBuilder();
        final ItemStack[] inv = Minecraft.getMinecraft().thePlayer.inventory.mainInventory;
        for (int i = 0; i < inv.length; i++) {
            if (inv[i] == null || inv[i].getItem() == Item.getItemFromBlock(Blocks.dirt)) continue;
            bag.append('@').append(i).append(' ').append(inv[i].getDisplayName()).append('x').append(inv[i].stackSize)
                    .append("; ");
        }
        final StringBuilder counted = new StringBuilder();
        for (ItemStack is : MeInventory.countItems(gui).values()) {
            counted.append(is.getDisplayName()).append('x').append(is.stackSize).append("; ");
        }
        DebugLog.log("CHAINTEST 背包=[" + bag + "] 可用=[" + counted + "]");
    }

    /**
     * 整合包自带的 Bogosorter 在客户端收到第一次键鼠输入前，让所有格子都“不可取出”。真实玩家要先动过鼠标键盘才能触发合成链；自测经 API
     * 直接触发，窗口在后台时收不到任何输入，这里替它打开开关。
     */
    private static void simulatePlayerInput() {
        try {
            Class.forName("com.cleanroommc.bogosorter.ShortcutHandler").getField("SetCanTakeStack").setBoolean(null, true);
        } catch (ClassNotFoundException e) {
            // 没装 Bogosorter
        } catch (ReflectiveOperationException e) {
            DebugLog.error("CHAINTEST 打开 Bogosorter 取物开关失败", e);
        }
    }

    private void fail(String reason, Throwable t) {
        if (t != null) DebugLog.error("CHAINTEST " + scenario, t);
        DebugLog.log("AUTOTEST RESULT FAIL " + scenario + " " + reason);
        AutoTest.INSTANCE.onChainTestFinished();
    }

    private List<BookmarkItem> woodChain() {
        final ItemStack log = new ItemStack(Blocks.log, 1, 0);
        final ItemStack planks = new ItemStack(Blocks.planks, 1, 0);
        final List<BookmarkItem> items = new ArrayList<>();
        final boolean ok = addStep(items, new ItemStack(Items.stick), planks, null, TARGET_STICKS)
                && addStep(items, planks, log, null, 0);
        return ok ? items : null;
    }

    private List<BookmarkItem> toolChain() {
        final ItemStack ingot = new ItemStack(Items.iron_ingot);
        final ItemStack plate = oreStack("plateIron");
        final ItemStack rod = oreStack("stickIron");
        final ItemStack bolt = oreStack("boltIron");
        final ItemStack screw = oreStack("screwIron");
        final ItemStack hammer = TestScenario.gtTool(TestScenario.HARD_HAMMER);
        final ItemStack file = TestScenario.gtTool(TestScenario.FILE);
        final ItemStack saw = TestScenario.gtTool(TestScenario.SAW);
        final List<BookmarkItem> items = new ArrayList<>();
        final boolean ok = addStep(items, plate, ingot, hammer, TARGET_PLATES)
                && addStep(items, screw, bolt, file, TARGET_SCREWS)
                && addStep(items, bolt, rod, saw, 0)
                && addStep(items, rod, ingot, file, 0);
        return ok ? items : null;
    }

    private static ItemStack oreStack(String name) {
        final List<ItemStack> ores = OreDictionary.getOres(name);
        for (ItemStack is : ores) {
            if (String.valueOf(Item.itemRegistry.getNameForObject(is.getItem())).startsWith("gregtech:")) return is.copy();
        }
        return ores.get(0).copy();
    }

    /** 把一步配方加进书签链；target 为 0 表示中间产物。 */
    private boolean addStep(List<BookmarkItem> items, ItemStack result, ItemStack input, ItemStack tool, long target) {
        final Recipe recipe = findCraftingRecipe(result, input, tool);
        if (recipe == null) {
            fail("找不到配方: " + result.getDisplayName() + " <- " + input.getDisplayName(), null);
            return false;
        }
        final long perCraft = Math.max(1, recipe.getResult().stackSize);
        DebugLog.log("CHAINTEST recipe " + describe(recipe));
        addRecipe(items, recipe, target == 0 ? 1 : (target + perCraft - 1) / perCraft);
        return true;
    }

    private static String describe(Recipe recipe) {
        final StringBuilder sb = new StringBuilder();
        sb.append(recipe.getResult().stackSize).append('x').append(recipe.getResult().getDisplayName()).append(" <- ");
        for (RecipeIngredient ingr : recipe.getIngredients()) {
            final ItemStack is = ingr.getItemStack();
            sb.append(is == null ? "?" : is.getDisplayName()).append(", ");
        }
        return sb.toString();
    }

    private static void addRecipe(List<BookmarkItem> items, Recipe recipe, long multiplier) {
        items.add(
                BookmarkItem.builder(-1, recipe.getResult(), recipe, BookmarkItemType.RESULT).multiplier(multiplier)
                        .build());
        final ItemStackSet ingredients = new ItemStackSet();
        for (RecipeIngredient ingr : recipe.getIngredients()) {
            ingredients.add(ingr.getItemStack());
        }
        for (ItemStack ingr : ingredients.values()) {
            items.add(
                    BookmarkItem.builder(-1, ingr, recipe, BookmarkItemType.INGREDIENT).multiplier(multiplier).build());
        }
    }

    /** 找一个“工作台合成”配方：产物与 result 相同，材料格只接受 input 或 tool（给了 tool 时两者都要出现）。 */
    private static Recipe findCraftingRecipe(ItemStack result, ItemStack input, ItemStack tool) {
        for (ICraftingHandler handler : GuiCraftingRecipe.getCraftingHandlers("item", result)) {
            if (!"crafting".equals(handler.getOverlayIdentifier())) continue;
            for (int i = 0; i < handler.numRecipes(); i++) {
                final PositionedStack res = handler.getResultStack(i);
                if (res == null || !NEIClientUtils.areStacksSameTypeCraftingWithNBT(res.item, result)) continue;
                final List<PositionedStack> ingredients = handler.getIngredientStacks(i);
                if (ingredients == null || ingredients.isEmpty()) continue;
                int inputs = 0;
                int tools = 0;
                for (PositionedStack ps : ingredients) {
                    if (ps.contains(input)) inputs++;
                    else if (tool != null && ps.contains(tool)) tools++;
                }
                if (inputs > 0 && inputs + tools == ingredients.size() && (tool == null || tools == 1)) {
                    return Recipe.of(handler, i);
                }
            }
        }
        return null;
    }
}
