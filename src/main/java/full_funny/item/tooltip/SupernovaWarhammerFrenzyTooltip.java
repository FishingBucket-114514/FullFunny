package full_funny.item.tooltip;

import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

/**
 * 「超新星巨锤」物品信息里「狂热」那一行的<b>自定义 tooltip 数据对象</b>。
 *
 * <p>玩家要求：在「狂热」二字前插入 {@code C:\Users\Administrator\Desktop\frenzy.png}
 * 那个图标。原版 {@code appendHoverText} 只能往 tooltip 里塞纯文字 / {@link Component}，
 * 画不了「一张图 + 文字」的同一行，所以把这一行换成
 * {@link net.minecraft.world.inventory.tooltip.TooltipComponent}，客户端
 * {@code ClientSupernovaWarhammerFrenzyTooltip} 负责先画图标再画文字
 * （注册见 {@code SupernovaWarhammerTooltipClient}）。
 *
 * <p>只持有要显示的文字（已经由事件处理器换成带下划线 / 青色的
 * {@link Component}），不引用任何客户端类，所以放在 common 侧也不会在专用服务端出错。
 */
public record SupernovaWarhammerFrenzyTooltip(Component text) implements TooltipComponent {
}
