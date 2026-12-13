package full_funny.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent;

import full_funny.FullFunnyMod;
import full_funny.client.gui.tooltip.ClientSupernovaWarhammerBeastlyTooltip;
import full_funny.client.gui.tooltip.ClientSupernovaWarhammerFrenzyTooltip;
import full_funny.item.tooltip.SupernovaWarhammerBeastlyTooltip;
import full_funny.item.tooltip.SupernovaWarhammerFrenzyTooltip;

/**
 * 「超新星巨锤」tooltip 自定义组件的客户端工厂注册（只在物理客户端加载）。
 *
 * <p>{@code SupernovaWarhammerTooltipEvents} 把「狂热」那一行换成
 * {@link SupernovaWarhammerFrenzyTooltip} 数据对象；这里把「数据对象 → 客户端绘制」的
 * 工厂注册给原版。没有这一行，{@code ClientTooltipComponent.create(TooltipComponent)}
 * 会对未知类型抛 {@code IllegalArgumentException: Unknown TooltipComponent}。
 *
 * <p>与 {@code WhirlwindLauncherTooltipClient} 是同一套模式：
 * 这个注册事件属于 mod 总线，{@code @EventBusSubscriber} 会按事件类型自动挂到 mod 总线。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerTooltipClient {

	private SupernovaWarhammerTooltipClient() {
	}

	@SubscribeEvent
	public static void onRegisterTooltipFactories(RegisterClientTooltipComponentFactoriesEvent event) {
		event.register(SupernovaWarhammerFrenzyTooltip.class, ClientSupernovaWarhammerFrenzyTooltip::new);
		event.register(SupernovaWarhammerBeastlyTooltip.class, ClientSupernovaWarhammerBeastlyTooltip::new);
	}
}
