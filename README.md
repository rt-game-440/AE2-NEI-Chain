# AE2 NEI Chain（ae2neichain）

GTNH 2.7+ 的 NEI 书签「合成链自动合成」原本只支持工作台类 GUI。本附属 mod 让 **AE2 ME 合成终端** 和 **无线合成终端（WCT）** 也能使用：

- 材料从 **ME 网络**（其次是背包）提取；背包里的合成工具（如 GT 的锤子、锉刀）用完还回背包；
- **中间产物存回 ME 网络**，下一步直接取用；**最终产物**（书签里要的物品）**放进背包**，背包满了再存 ME；
- 合成链结束后在**聊天栏输出汇总**：每种产物合成了多少、去了哪里，失败的步骤标红并写明原因（材料不足、没有权限等）；
- 合成链计算、合成树、可合成面板、配方缺料提示（NEI 2.8.178 起还有「按可合成排序」）会把 ME 库存算作「已有物品」。

用法与工作台相同：在书签组上切到 crafting 模式，打开 ME 合成终端，按 `Shift + 合成键`（`Ctrl + Shift + 合成键` 表示计入已有库存）。

> 客户端和服务端都需要安装（单人存档天然满足）。服务端没装时客户端自动不接管，行为与原版一致。

## 原理

| 问题 | 处理 |
|---|---|
| NEE/AE2 的终端 overlay handler 没实现 `transferRecipe/canCraft/craft`，NEI 合成链直接跳过 | 打开终端时把原 handler 包装成 `ChainAwareTerminalOverlayHandler`，保留原有填格/缺料显示，补上这三个方法 |
| 包装后 NEE 认不出自己的 handler，配方旁的按钮失去 `Ctrl／Alt` 点击下单 | NEI 生成配方按钮时，替 NEE 换回它的下单按钮（`NeeCompat`） |
| NEI 统计「已有物品」时只读 GUI 槽位，看不到 ME | Mixin 在统计结果里追加终端 ME 视图（`GuiMEMonitorable.repo`）。NEI 2.8.177 及以前统计入口是 `AutoCraftingManager.getInventoryItems`，2.8.178 起改为 `ItemStackAmount.of(GuiContainer)`；两处都注入且找不到目标时跳过，同一个 jar 兼容新旧版本；启动时若两处都没接上，游戏日志里会有一条警告（`NeiCompat`） |
| 产物需要回存 ME | 自定义包 `PacketChainCraft`：服务端主线程填格（同 AE2 NEI 填格逻辑）→ 调 AE2 `SlotCraftingTerm.craftItem` 批量合成 → 产物 `poweredInsert` 回 ME → 残留材料回 ME，tick 末尾回执 |

## 构建与部署

```bash
pwsh scripts/build.ps1
```

```bash
pwsh scripts/deploy.ps1 -Debug
```

编译期依赖直接引用测试实例 mods 目录里的 jar（`gradle.properties` 的 `gtnhInstance`），保证与实际运行版本一致。

## 自动验收

```bash
pwsh scripts/autotest.ps1
```

流程：构建 → 部署（`autoTest=true`）→ 启动实例 → 自动新建创造超平坦世界 `ae2neichain-autotest` → 打开玩家背包停留 3 秒（`PLAYER_INV`，#5 在新版 NEI 上就是这一步崩溃）→ 依次对每个场景执行 `/ae2neichain e2e <场景>`（搭控制器+创造能源+驱动器+合成终端，按场景放入材料，打开终端）→ 用 NEI 合成链 API 执行合成链 → `report final` 判定 → 退出游戏。场景：`WOOD`（原木 → 木板 → 16 木棍）、`GT_ME`（铁锭 → 4 铁板 + 8 铁螺丝，用锤、锉、锯，工具在 ME）、`GT_INV`（同上，工具在背包）、`GT_BREAK`（锤子中途用坏，换备用的继续）、`GT_FULL`（背包除工具外全满）、`NEE_ORDER`（不跑合成链：网络里放一个木棍样板，打开木棍配方，按住 `Ctrl` 点击配方旁的按钮，应弹出 AE2 下单界面；模拟按键依赖 lwjgl3ify）。`e2e` 会清空玩家背包并换掉测试驱动器里的存储元件，只在测试存档里使用。退出码 0 表示全部通过。全程无需鼠标键盘操作（整合包自带的 Bogosorter 在收到第一次键鼠输入前让所有格子“不可取出”，自测会代为打开这个开关）。

日志：`<实例>/.minecraft/logs/ae2neichain/yyyy-MM-dd HH-mm-ss.log`（仅 `debug=true` 时写入）。

调试命令（`debug=true` 时注册，需 OP）：`/ae2neichain setup | open | e2e [场景] | report [final 场景]`。

## 联机验收（独立服务端 + 客户端）

```bash
pwsh scripts/autotest-server.ps1
```

默认用 GTNH 2.9.3。首次运行会把官方服务端包下载解压到 `D:\mc\GTNH-<版本>-Server-Test`（启动服务端即表示同意 Minecraft EULA）；客户端用 Prism 实例 `GTNH-<版本>-Test`，以离线玩家 `AE2Test` 在启动时直连本机服务端（端口 25599）。服务端只监听本机。分三个阶段，每个阶段各启动一次两端：

| 阶段 | 装本 mod 的一端 | 验什么 |
|---|---|---|
| `BOTH` | 两端 | 与单机验收相同的全部场景，合成结果由服务端判定 |
| `NO_SERVER_MOD` | 仅客户端 | 打开背包和合成终端、发起合成链不出错且不发合成请求，`Ctrl` 点击下单照常可用 |
| `NO_CLIENT_MOD` | 仅服务端 | 客户端能进服，停留 60 秒不掉线 |

模拟远程服务器加 `-LatencyMs 200`（单程延迟，游戏内 ping 约两倍）。游戏偶尔在启动阶段原生崩溃（`SDL3.dll`），没进服就退出的阶段会自动重试一次。只跑部分阶段用 `-Phase NO_SERVER_MOD,NO_CLIENT_MOD`；`NO_SERVER_MOD` 依赖 `BOTH` 留下的测试世界。服务端控制台日志保存在服务端目录的 `logs/autotest-console-<阶段>.log`。

客户端实际连的是本地中转端口 25600（`scripts/DelayProxy.java`），它让服务端的首个回应晚 2 秒到达：Forge 启动直连时有 `FMLClientHandler.playClientBlock` 竞态（与本 mod 无关），本机回环下约一半的启动会在进世界前自己断开。

## 配置 `config/ae2neichain.cfg`

| 键 | 默认 | 说明 |
|---|---|---|
| `debug` | false | 调试日志与调试命令 |
| `autoTest` | false | 启动即自动验收并退出（仅 autotest 脚本临时开启） |
| `autoTestRemote` | false | 联机验收时客户端进服后自测（仅 autotest-server 脚本临时开启） |
| `maxCraftsPerRequest` | 64 | 单次请求最大合成次数 |
| `replyTimeoutMillis` | 5000 | 客户端等待回执超时 |

## 已测试环境

同一个 jar 在以下三套环境通过游戏内自动验收：

- GTNH 2.9.3（NEI 2.8.178-GTNH、AE2 rv3-beta-1104-GTNH、NotEnoughEnergistics 1.8.0、WirelessCraftingTerminal 1.12.18）；
- GTNH 2.9.0（NEI 2.8.171-GTNH、AE2 rv3-beta-1095-GTNH、NotEnoughEnergistics 1.7.50、WirelessCraftingTerminal 1.12.17）；
- GTNH 2.9.0-beta-3（NEI 2.8.130-GTNH、AE2 rv3-beta-1050-GTNH、NotEnoughEnergistics 1.7.41）。对其他实例跑验收：`pwsh scripts/autotest.ps1 -Instance <实例目录> -SkipBuild`。

NEI 2.8.178 起合成链默认先慢后快地分小批合成（服务器给了 `autocraft-instant` 权限的玩家除外），在终端里同样生效，本 mod 不绕过这个限速。

GTNH 2.9.3 另通过了独立服务端的联机验收（见上文；服务端与客户端在同一台机器，用单程 200 ms 的模拟延迟跑过）。

无线合成终端与 ME 合成终端走同一代码路径，但尚未做游戏内端到端测试。

## 许可证

[MIT](LICENSE)
