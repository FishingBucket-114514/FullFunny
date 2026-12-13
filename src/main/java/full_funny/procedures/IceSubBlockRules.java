package full_funny.procedures;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * 冰块「填装物」（SubBlock）的判定。
 *
 * <p>冰块本身只认两种填装物：
 * <ul>
 *   <li><b>任意方块物品</b> —— 命中时按方块的硬度结算伤害 / 范围伤害 / 碎屑，
 *       砸到方块时还会模拟空手右键（门、按钮、音符盒……）；</li>
 *   <li><b>龙息 / 回响碎片</b> —— 分别生成龙火球 / 音爆。</li>
 * </ul>
 * 其它物品（弓、弩、附魔书、箭、末影珍珠……）都不是 SubBlock，不能拿来填装。
 *
 * <p>这个判据同时被「玩家手扔冰块」和「旋风发射器发射冰块」使用，
 * 免得两边各写一份、以后改了一边忘了另一边。
 */
public final class IceSubBlockRules {

    private IceSubBlockRules() {
    }

    /** {@code stack} 能不能作为冰块的 SubBlock 填装物。 */
    public static boolean isPayload(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        return stack.getItem() instanceof BlockItem
                || stack.is(Items.DRAGON_BREATH)
                || stack.is(Items.ECHO_SHARD);
    }
}
