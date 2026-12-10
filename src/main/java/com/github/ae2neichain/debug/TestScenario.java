package com.github.ae2neichain.debug;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

/** 自动验收场景。GT 工具经反射创建，避免编译期依赖 GregTech。 */
public enum TestScenario {

    /** 原木 → 木板 → 木棍。 */
    WOOD,
    /** 铁锭 → 板（锤）；铁锭 → 杆（锉）→ 螺栓（锯）→ 螺丝（锉），工具存在 ME 里。 */
    GT_ME,
    /** 同上，工具放在玩家背包里。 */
    GT_INV,
    /** 同 GT_INV，但第一把锤子只能再用 2 次，背包里另有一把备用。 */
    GT_BREAK,
    /** 同 GT_INV，但背包其余格子全部塞满：工具借出后腾出的格子是仅有的空位，产物只能进 ME。 */
    GT_FULL,
    /** 按住 Ctrl 点击 NEI 配方按钮，向 ME 网络下单（NEE 的功能）。 */
    NEE_ORDER;

    public static final int SAW = 10;
    public static final int HARD_HAMMER = 12;
    public static final int FILE = 18;

    public boolean usesTools() {
        return this != WOOD && this != NEE_ORDER;
    }

    /** 只剩 uses 次合成耐久的工具（每次合成损耗 400）。 */
    public static ItemStack wornTool(int id, int uses) {
        final ItemStack tool = gtTool(id);
        final NBTTagCompound stats = tool.getTagCompound().getCompoundTag("GT.ToolStats");
        stats.setLong("Damage", stats.getLong("MaxDamage") - 400L * uses);
        return tool;
    }

    public static ItemStack gtTool(int id) {
        try {
            final Class<?> materials = Class.forName("gregtech.api.enums.Materials");
            final Class<?> toolClass = Class.forName("gregtech.common.items.MetaGeneratedTool01");
            final Object item = toolClass.getField("INSTANCE").get(null);
            return (ItemStack) toolClass
                    .getMethod("getToolWithStats", int.class, int.class, materials, materials, long[].class)
                    .invoke(
                            item,
                            id,
                            1,
                            materials.getField("Iron").get(null),
                            materials.getField("Wood").get(null),
                            null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法创建 GT 工具 " + id, e);
        }
    }
}
