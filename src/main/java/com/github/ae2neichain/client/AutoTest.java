package com.github.ae2neichain.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.renderer.InventoryEffectRenderer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.util.ForgeDirection;

import com.github.ae2neichain.ModConfig;
import com.github.ae2neichain.debug.DebugLog;
import com.github.ae2neichain.debug.TestScenario;

import appeng.api.parts.IPartHost;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * 全自动验收（debug=true 且 autoTest=true）：主菜单就绪后新建创造超平坦世界 → 打开玩家背包停留 3 秒（PLAYER_INV）→ 逐个场景执行 /ae2neichain e2e → 等待自测与 report 完成 → 退出游戏。
 * 结果写入 logs/ae2neichain 调试日志（AUTOTEST RESULT 行）。
 * <p>
 * autoTestRemote=true 时改为联机验收：不建世界，等启动器直连进服。服务端装了本 mod 时跑同样的场景（合成结果由服务端判定、写在服务端日志里）；
 * 没装时沿用世界里已搭好的终端，只验证 {@link #WITHOUT_SERVER_MOD} 里的操作不出错。
 */
public final class AutoTest {

    public static final AutoTest INSTANCE = new AutoTest();
    private static final String WORLD = "ae2neichain-autotest";
    /** 服务端没装本 mod 时仍应可用的操作：发起合成链（应当什么都不做）、NEE 的 Ctrl 点击下单。NEE_ORDER 依赖上一轮留下的样板，放在最后。 */
    private static final TestScenario[] WITHOUT_SERVER_MOD = { TestScenario.WOOD, TestScenario.NEE_ORDER };

    private enum Stage {
        WAIT_MENU,
        WAIT_WORLD,
        PLAYER_INV,
        RUNNING,
        QUITTING,
        DONE
    }

    private Stage stage = Stage.WAIT_MENU;
    private int ticks;
    private int scenario;
    private volatile boolean reportReceived;

    private AutoTest() {}

    public static boolean enabled() {
        return ModConfig.debug && ModConfig.autoTest;
    }

    /** report 输出后由 ChainTestRunner 回调。 */
    public void onChainTestFinished() {
        reportReceived = true;
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !enabled() || stage == Stage.DONE) return;
        final Minecraft mc = Minecraft.getMinecraft();
        ticks++;
        // 验收期间窗口常在后台：失焦自动暂停会连同单机服务端一起停住，验收只能等到超时
        mc.gameSettings.pauseOnLostFocus = false;
        switch (stage) {
            case WAIT_MENU:
                if (ModConfig.autoTestRemote) {
                    // 启动器用 --server 直连，连接界面期间不能当成主菜单去创建本地世界
                    if (mc.theWorld != null) {
                        stage = Stage.WAIT_WORLD;
                        ticks = 0;
                    } else if (ticks > 20 * 600) {
                        fail("等待进入服务器超时");
                    }
                    break;
                }
                // 等主菜单稳定后进入
                if (mc.theWorld == null && mc.currentScreen != null && ticks > 100) {
                    DebugLog.log("AUTOTEST 创建测试世界 " + WORLD);
                    mc.getSaveLoader().flushCache();
                    mc.getSaveLoader().deleteWorldDirectory(WORLD);
                    final WorldSettings settings = new WorldSettings(
                            20261108L,
                            WorldSettings.GameType.CREATIVE,
                            false,
                            false,
                            WorldType.FLAT);
                    settings.enableCommands();
                    mc.launchIntegratedServer(WORLD, WORLD, settings);
                    stage = Stage.WAIT_WORLD;
                    ticks = 0;
                }
                break;
            case WAIT_WORLD:
                // 联机时服务端可能没装本 mod；进服 200 tick 后还没收到握手就按没装处理
                if (mc.thePlayer != null && mc.theWorld != null
                        && (ClientState.serverSupported || ModConfig.autoTestRemote)) {
                    if (ticks > 200) {
                        // 等同按 E：NEI 会在背包界面上排版并绘制物品面板与提示（#5 在新版 NEI 上正是这一步崩溃）
                        DebugLog.log("AUTOTEST 打开玩家背包");
                        mc.displayGuiScreen(new GuiInventory(mc.thePlayer));
                        stage = Stage.PLAYER_INV;
                        ticks = 0;
                    }
                } else {
                    ticks = 0;
                }
                if (ticks > 20 * 600) fail("等待世界加载超时");
                break;
            case PLAYER_INV:
                if (mc.thePlayer == null) {
                    fail("与服务器断开连接");
                } else if (ticks > 60) {
                    // 创造模式下 GuiInventory 会自动换成创造物品栏，与按 E 一致；两者都继承 InventoryEffectRenderer
                    if (mc.currentScreen instanceof InventoryEffectRenderer) {
                        DebugLog.log("AUTOTEST RESULT PASS PLAYER_INV 背包界面正常显示 3 秒");
                        mc.thePlayer.closeScreen();
                        runScenario(mc);
                    } else {
                        fail("PLAYER_INV 背包界面被关闭，当前界面: " + mc.currentScreen);
                    }
                }
                break;
            case RUNNING:
                if (mc.thePlayer == null) {
                    fail("与服务器断开连接");
                } else if (reportReceived) {
                    if (ticks > 60) {
                        if (++scenario < scenarios().length) {
                            runScenario(mc);
                        } else {
                            stage = Stage.QUITTING;
                            ticks = 0;
                        }
                    }
                } else if (ticks > 20 * 300) {
                    fail("合成链自测超时");
                }
                break;
            case QUITTING:
                if (ticks > 40) {
                    DebugLog.log("AUTOTEST 结束，退出游戏");
                    stage = Stage.DONE;
                    mc.shutdown();
                }
                break;
            default:
                break;
        }
    }

    private static TestScenario[] scenarios() {
        return ClientState.serverSupported ? TestScenario.values() : WITHOUT_SERVER_MOD;
    }

    private void runScenario(Minecraft mc) {
        final TestScenario next = scenarios()[scenario];
        DebugLog.log("AUTOTEST 执行场景 " + next);
        reportReceived = false;
        stage = Stage.RUNNING;
        ticks = 0;
        if (ClientState.serverSupported) {
            mc.thePlayer.sendChatMessage("/ae2neichain e2e " + next);
            return;
        }
        // 没有服务端命令可用：客户端自己准备自测，再像玩家那样右键打开终端
        ChainTestRunner.INSTANCE.arm(next);
        if (!rightClickTerminal(mc)) fail(next + " 附近找不到合成终端（需先跑过两端都装本 mod 的联机验收）");
    }

    private static boolean rightClickTerminal(Minecraft mc) {
        final int px = MathHelper.floor_double(mc.thePlayer.posX);
        final int py = MathHelper.floor_double(mc.thePlayer.boundingBox.minY);
        final int pz = MathHelper.floor_double(mc.thePlayer.posZ);
        for (int x = px - 4; x <= px + 4; x++) {
            for (int y = py - 1; y <= py + 2; y++) {
                for (int z = pz - 4; z <= pz + 4; z++) {
                    final TileEntity te = mc.theWorld.getTileEntity(x, y, z);
                    if (!(te instanceof IPartHost) || ((IPartHost) te).getPart(ForgeDirection.WEST) == null) continue;
                    // 点在朝西的终端面板上
                    mc.playerController.onPlayerRightClick(
                            mc.thePlayer,
                            mc.theWorld,
                            mc.thePlayer.inventory.getCurrentItem(),
                            x,
                            y,
                            z,
                            ForgeDirection.WEST.ordinal(),
                            Vec3.createVectorHelper(x, y + 0.5, z + 0.5));
                    return true;
                }
            }
        }
        return false;
    }

    private void fail(String reason) {
        DebugLog.log("AUTOTEST RESULT FAIL " + reason);
        stage = Stage.QUITTING;
        ticks = 0;
    }
}
