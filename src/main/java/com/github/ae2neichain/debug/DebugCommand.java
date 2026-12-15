package com.github.ae2neichain.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.block.Block;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.MathHelper;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.oredict.OreDictionary;

import com.github.ae2neichain.NeiCompat;
import com.github.ae2neichain.network.ChainNetwork;
import com.github.ae2neichain.network.PacketRunChainTest;
import com.github.ae2neichain.server.TerminalChainCrafter;

import appeng.api.AEApi;
import appeng.api.config.Actionable;
import appeng.api.definitions.IBlocks;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridHost;
import appeng.api.networking.IGridNode;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.networking.storage.IStorageGrid;
import appeng.api.parts.IPartHost;
import appeng.api.storage.IMEMonitor;
import appeng.api.storage.data.IAEItemStack;
import appeng.api.util.AEColor;
import appeng.core.sync.GuiBridge;
import appeng.tile.misc.TileInterface;
import appeng.tile.storage.TileDrive;
import appeng.util.Platform;
import appeng.util.item.AEItemStack;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * 调试命令（仅 debug=true 时注册）：
 * <ul>
 * <li>setup：在玩家东侧搭建 控制器 + 创造能源 + ME 驱动器(64k) + 合成终端（空存储元件）</li>
 * <li>open：为玩家打开该合成终端</li>
 * <li>e2e [场景]：setup（若未搭建）→ 重置库存 → 通知客户端自测 → 打开终端</li>
 * <li>report [final 场景]：输出测试物品数量与最近的合成记录，final 时给出判定</li>
 * </ul>
 */
public class DebugCommand extends CommandBase {

    private static final Pattern CRAFTED = Pattern.compile(" crafted=(\\d+) ");

    private static int dim = Integer.MIN_VALUE;
    private static int cx, cy, cz; // 控制器坐标；线缆总线在 (cx-1, cy, cz)，终端朝西

    private static final List<Runnable> LATER = new ArrayList<>();
    private static int laterDelay;
    private static boolean tickRegistered;

    @Override
    public String getCommandName() {
        return "ae2neichain";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/ae2neichain <setup|open|e2e [scenario]|report [final scenario]>";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length < 1) throw new WrongUsageException(getCommandUsage(sender));
        final String sub = args[0];
        if ("report".equals(sub)) {
            if (args.length > 2 && "final".equals(args[1])) judge(sender, TestScenario.valueOf(args[2]));
            report(sender);
            return;
        }
        final EntityPlayerMP player = getCommandSenderAsPlayer(sender);
        if ("setup".equals(sub)) {
            setup(player);
        } else if ("open".equals(sub)) {
            open(player);
        } else if ("e2e".equals(sub)) {
            final TestScenario scenario = args.length > 1 ? TestScenario.valueOf(args[1]) : TestScenario.WOOD;
            if (dim != player.dimension) setup(player);
            // 等网络就绪再按场景重置库存
            later(60, new Runnable() {

                @Override
                public void run() {
                    prepare(player, scenario);
                    later(40, new Runnable() {

                        @Override
                        public void run() {
                            report(player);
                            ChainNetwork.sendTo(new PacketRunChainTest(scenario.name()), player);
                            open(player);
                        }
                    });
                }
            });
        } else {
            throw new WrongUsageException(getCommandUsage(sender));
        }
    }

    /** 换一个空存储元件、清空背包，再放入场景所需的材料和工具。 */
    private void prepare(EntityPlayerMP player, TestScenario scenario) {
        insertEmptyCell(player.worldObj);
        setStickPattern(player.worldObj, scenario == TestScenario.NEE_ORDER);
        for (int i = 0; i < player.inventory.mainInventory.length; i++) player.inventory.mainInventory[i] = null;
        final IMEMonitor<IAEItemStack> storage = storage();
        if (storage == null) {
            say(player, "FAIL: ME 网络未就绪");
            return;
        }
        if (!scenario.usesTools()) {
            inject(storage, new ItemStack(Blocks.log, 64, 0));
        } else {
            inject(storage, new ItemStack(Items.iron_ingot, 64));
            if (scenario == TestScenario.GT_BREAK) {
                player.inventory.addItemStackToInventory(TestScenario.wornTool(TestScenario.HARD_HAMMER, 2));
            }
            for (int id : new int[] { TestScenario.HARD_HAMMER, TestScenario.FILE, TestScenario.SAW }) {
                if (scenario == TestScenario.GT_ME) inject(storage, TestScenario.gtTool(id));
                else player.inventory.addItemStackToInventory(TestScenario.gtTool(id));
            }
        }
        if (scenario == TestScenario.GT_FULL) {
            final ItemStack[] inv = player.inventory.mainInventory;
            for (int i = 0; i < inv.length; i++) {
                if (inv[i] == null) inv[i] = new ItemStack(Blocks.dirt, 64);
            }
        }
        player.inventoryContainer.detectAndSendChanges();
        say(player, "场景 " + scenario + " 库存已就绪");
    }

    private static void inject(IMEMonitor<IAEItemStack> storage, ItemStack stack) {
        storage.injectItems(AEItemStack.create(stack), Actionable.MODULATE, new BaseActionSource());
    }

    private static void insertEmptyCell(World w) {
        final TileEntity drive = w.getTileEntity(cx + 2, cy, cz);
        if (drive instanceof TileDrive) {
            final IInventory inv = ((TileDrive) drive).getInternalInventory();
            inv.setInventorySlotContents(0, null);
            inv.setInventorySlotContents(0, AEApi.instance().definitions().items().cell64k().maybeStack(1).orNull());
        }
    }

    /** NEE 只对网络里可下单的物品弹出下单界面：在控制器旁放一个 ME 接口，内含“木板 → 木棍”处理样板。 */
    private static void setStickPattern(World w, boolean present) {
        if (!present) {
            w.setBlockToAir(cx, cy, cz + 1);
            return;
        }
        place(w, cx, cy, cz + 1, AEApi.instance().definitions().blocks().iface().maybeBlock().orNull());
        final ItemStack pattern = AEApi.instance().definitions().items().encodedPattern().maybeStack(1).orNull();
        final NBTTagCompound tag = new NBTTagCompound();
        tag.setTag("in", stackList(new ItemStack(Blocks.planks, 2, 0)));
        tag.setTag("out", stackList(new ItemStack(Items.stick, 4)));
        pattern.setTagCompound(tag);
        ((TileInterface) w.getTileEntity(cx, cy, cz + 1)).getInventoryByName("patterns")
                .setInventorySlotContents(0, pattern);
    }

    private static NBTTagList stackList(ItemStack stack) {
        final NBTTagList list = new NBTTagList();
        list.appendTag(stack.writeToNBT(new NBTTagCompound()));
        return list;
    }

    private static void say(ICommandSender sender, String msg) {
        sender.addChatMessage(new ChatComponentText("[ae2neichain] " + msg));
        DebugLog.log("CMD " + msg);
    }

    private void setup(final EntityPlayerMP player) {
        final World w = player.worldObj;
        final int px = MathHelper.floor_double(player.posX);
        final int py = MathHelper.floor_double(player.posY);
        final int pz = MathHelper.floor_double(player.posZ);
        dim = player.dimension;
        cx = px + 3;
        cy = py;
        cz = pz;

        final IBlocks blocks = AEApi.instance().definitions().blocks();
        for (int dx = -1; dx <= 2; dx++) {
            w.setBlock(cx + dx, cy - 1, cz, Blocks.stone);
            w.setBlockToAir(cx + dx, cy + 1, cz);
        }
        place(w, cx, cy, cz, blocks.controller().maybeBlock().orNull());
        place(w, cx + 1, cy, cz, blocks.energyCellCreative().maybeBlock().orNull());
        place(w, cx + 2, cy, cz, blocks.drive().maybeBlock().orNull());
        place(w, cx - 1, cy, cz, blocks.multiPart().maybeBlock().orNull());

        insertEmptyCell(w);

        final TileEntity bus = w.getTileEntity(cx - 1, cy, cz);
        if (bus instanceof IPartHost) {
            final IPartHost host = (IPartHost) bus;
            host.addPart(
                    AEApi.instance().definitions().parts().cableGlass().stack(AEColor.Transparent, 1),
                    ForgeDirection.UNKNOWN,
                    player);
            host.addPart(
                    AEApi.instance().definitions().parts().craftingTerminal().maybeStack(1).orNull(),
                    ForgeDirection.WEST,
                    player);
        }

        // 面朝终端
        player.playerNetServerHandler.setPlayerLocation(px + 0.5, py, pz + 0.5, -90f, 0f);
        say(player, "已搭建 ME 网络，控制器位于 " + cx + "," + cy + "," + cz);

    }

    private static void place(World w, int x, int y, int z, Block block) {
        if (block != null) w.setBlock(x, y, z, block);
    }

    private void open(EntityPlayerMP player) {
        final World w = player.worldObj;
        final TileEntity bus = dim == player.dimension ? w.getTileEntity(cx - 1, cy, cz) : null;
        if (bus == null) {
            say(player, "FAIL: 未找到合成终端，请先 setup");
            return;
        }
        Platform.openGUI(player, bus, ForgeDirection.WEST, GuiBridge.GUI_CRAFTING_TERMINAL);
    }

    private static IMEMonitor<IAEItemStack> storage() {
        if (dim == Integer.MIN_VALUE) return null;
        final World w = FMLCommonHandler.instance().getMinecraftServerInstance().worldServerForDimension(dim);
        final TileEntity te = w.getTileEntity(cx, cy, cz);
        if (!(te instanceof IGridHost)) return null;
        final IGridNode node = ((IGridHost) te).getGridNode(ForgeDirection.UNKNOWN);
        final IGrid grid = node == null ? null : node.getGrid();
        if (grid == null) return null;
        final IStorageGrid sg = grid.getCache(IStorageGrid.class);
        return sg == null ? null : sg.getItemInventory();
    }

    private static long count(IMEMonitor<IAEItemStack> storage, ItemStack stack) {
        final IAEItemStack found = storage.getStorageList().findPrecise(AEItemStack.create(stack));
        return found == null ? 0 : found.getStackSize();
    }

    private static void report(ICommandSender sender) {
        final IMEMonitor<IAEItemStack> storage = storage();
        if (storage == null) {
            say(sender, "REPORT FAIL: 没有可用的测试 ME 网络");
        } else {
            say(
                    sender,
                    "REPORT log=" + count(storage, new ItemStack(Blocks.log, 1, 0))
                            + " planks="
                            + count(storage, new ItemStack(Blocks.planks, 1, 0))
                            + " stick="
                            + count(storage, new ItemStack(Items.stick))
                            + " invStick="
                            + countInv(sender, new ItemStack(Items.stick))
                            + " invPlanks="
                            + countInv(sender, new ItemStack(Blocks.planks, 1, 0)));
        }
        synchronized (TerminalChainCrafter.RECENT) {
            for (String line : TerminalChainCrafter.RECENT) DebugLog.log("RECENT " + line);
            TerminalChainCrafter.RECENT.clear();
        }
    }

    private static long countInv(ICommandSender sender, ItemStack stack) {
        if (!(sender instanceof EntityPlayer)) return -1;
        long n = 0;
        for (ItemStack s : ((EntityPlayer) sender).inventory.mainInventory) {
            if (s != null && s.isItemEqual(stack)) n += s.stackSize;
        }
        return n;
    }

    /** 自测判定：最终产物进背包、中间产物不进背包、材料确有消耗、没有失败的请求；GT 场景下三把工具都还在原来的地方（ME，或原背包槽位）。 */
    private static void judge(ICommandSender sender, TestScenario scenario) {
        final IMEMonitor<IAEItemStack> storage = storage();
        if (storage == null) {
            say(sender, "AUTOTEST RESULT FAIL " + scenario + " 没有测试 ME 网络");
            return;
        }
        int requests = 0;
        int errors = 0;
        int crafted = 0;
        synchronized (TerminalChainCrafter.RECENT) {
            for (String line : TerminalChainCrafter.RECENT) {
                if (!line.startsWith("craft ")) continue;
                requests++;
                if (!line.contains("error=- ")) errors++;
                final Matcher m = CRAFTED.matcher(line);
                if (m.find()) crafted += Integer.parseInt(m.group(1));
            }
        }
        final boolean batched = requestsBatched(requests, crafted);
        final boolean pass;
        final String detail;
        if (!scenario.usesTools()) {
            final long logs = count(storage, new ItemStack(Blocks.log, 1, 0));
            final long sticks = countInv(sender, new ItemStack(Items.stick));
            final long planks = countInv(sender, new ItemStack(Blocks.planks, 1, 0));
            pass = sticks >= 16 && planks == 0 && logs < 64 && batched;
            detail = "invStick=" + sticks + " invPlanks=" + planks + " log=" + logs;
        } else {
            final long plates = countOre(sender, "plateIron");
            final long screws = countOre(sender, "screwIron");
            final long middle = countOre(sender, "stickIron") + countOre(sender, "boltIron");
            final long ingots = count(storage, new ItemStack(Items.iron_ingot));
            long mePlates = 0;
            long meScrews = 0;
            final StringBuilder meTools = new StringBuilder();
            for (IAEItemStack ais : storage.getStorageList()) {
                final ItemStack s = ais.getItemStack();
                if (hasOre(s, "plateIron")) mePlates += ais.getStackSize();
                if (hasOre(s, "screwIron")) meScrews += ais.getStackSize();
                if (isTool(s)) meTools.append(describeTool(s)).append("; ");
            }
            final StringBuilder bagTools = new StringBuilder();
            final StringBuilder bagSlots = new StringBuilder();
            final ItemStack[] inv = ((EntityPlayer) sender).inventory.mainInventory;
            for (int i = 0; i < inv.length; i++) {
                if (inv[i] == null || !isTool(inv[i])) continue;
                bagTools.append('@').append(i).append(' ').append(describeTool(inv[i])).append("; ");
                bagSlots.append(i).append('=').append(inv[i].getItemDamage()).append(' ');
            }
            final boolean toolsKept;
            if (scenario == TestScenario.GT_ME) {
                toolsKept = bagSlots.length() == 0 && meTools.toString().split(";").length == 4;
            } else {
                // 工具应回到原槽位；GT_BREAK 里 0 号槽的锤子用坏消失，剩下备用锤和另两把
                final int first = scenario == TestScenario.GT_BREAK ? 1 : 0;
                final String expected = first + "=" + TestScenario.HARD_HAMMER + " " + (first + 1) + "="
                        + TestScenario.FILE + " " + (first + 2) + "=" + TestScenario.SAW + " ";
                toolsKept = meTools.length() == 0 && expected.equals(bagSlots.toString());
            }
            final boolean products = scenario == TestScenario.GT_FULL
                    ? plates == 0 && screws == 0 && mePlates >= 4 && meScrews >= 8
                    : plates >= 4 && screws >= 8;
            pass = products && middle == 0 && ingots < 64 && toolsKept && batched;
            detail = "invPlate=" + plates + " invScrew=" + screws + " mePlate=" + mePlates + " meScrew=" + meScrews
                    + " invMiddle=" + middle + " ingot=" + ingots + " ME工具=[" + meTools + "] 背包工具=[" + bagTools + "]";
        }
        say(
                sender,
                "AUTOTEST RESULT " + (pass && errors == 0 ? "PASS" : "FAIL") + " " + scenario +  " requests=" + requests
                        + " crafted=" + crafted
                        + " errors=" + errors + " " + detail);
    }

    /**
     * 下单是否成批：用来确认合成链没有退化成逐个合成、也没有空跑的请求。
     * <p>
     * 旧版 NEI 每个配方一次最多下单 64 份，这几个场景 4 次请求以内。NEI 2.8.178 起默认按 CraftRampThrottle 限速（起步每秒 8 次合成、每 100ms
     * 下单一次，服务器给了 autocraft-instant 权限的玩家除外），小场景几乎每次只合成 1~2 份，请求数接近总合成次数，这是 NEI 有意的限速；此时只要求每个请求至少合成
     * 1 份（请求数不超过总合成次数）。
     */
    private static boolean requestsBatched(int requests, int crafted) {
        return NeiCompat.throttlesAutocraft() ? requests <= crafted : requests <= 4;
    }

    private static boolean isTool(ItemStack s) {
        return s.getItem() == TestScenario.gtTool(TestScenario.FILE).getItem();
    }

    private static String describeTool(ItemStack s) {
        return s.getItemDamage() + " 损耗="
                + (s.hasTagCompound() ? s.getTagCompound().getCompoundTag("GT.ToolStats").getLong("Damage") : -1);
    }

    private static boolean hasOre(ItemStack s, String name) {
        for (int id : OreDictionary.getOreIDs(s)) {
            if (name.equals(OreDictionary.getOreName(id))) return true;
        }
        return false;
    }

    private static long countOre(ICommandSender sender, String name) {
        long n = 0;
        for (ItemStack s : ((EntityPlayer) sender).inventory.mainInventory) {
            if (s != null && hasOre(s, name)) n += s.stackSize;
        }
        return n;
    }

    private static void later(int ticks, Runnable task) {
        if (!tickRegistered) {
            tickRegistered = true;
            FMLCommonHandler.instance().bus().register(new Ticker());
        }
        synchronized (LATER) {
            LATER.add(task);
            laterDelay = Math.max(laterDelay, ticks);
        }
    }

    public static class Ticker {

        @SubscribeEvent
        public void onTick(TickEvent.ServerTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            final List<Runnable> run = new ArrayList<>();
            synchronized (LATER) {
                if (LATER.isEmpty() || --laterDelay > 0) return;
                run.addAll(LATER);
                LATER.clear();
            }
            for (Runnable r : run) {
                try {
                    r.run();
                } catch (Throwable t) {
                    DebugLog.error("调试任务异常", t);
                }
            }
        }
    }
}
