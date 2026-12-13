package full_funny.item.tooltip;

import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;

/**
 * 「旋风发射器」物品 tooltip 的<b>数据对象</b>（客户端渲染见
 * {@code full_funny.client.gui.tooltip.ClientWhirlwindLauncherTooltip}）。
 *
 * <p>只持有物品栈本身；几行内容（朝向 / 剩余风量 / 包含 / 改装物）由客户端从
 * {@code CUSTOM_DATA → full_funny:launcher} 里读 {@code Facing}、{@code WindOpacity} 与 {@code Ammo} 得到。
 * 这样这个类不需要注册表 / 客户端类，放在 common 侧也不会在专用服务端出错。
 */
public record WhirlwindLauncherTooltip(ItemStack stack) implements TooltipComponent {
}
