package full_funny.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientTooltipComponentFactoriesEvent;

import full_funny.FullFunnyMod;
import full_funny.client.gui.tooltip.ClientWhirlwindLauncherTooltip;
import full_funny.item.tooltip.WhirlwindLauncherTooltip;

/**
 * 「旋风发射器」物品 tooltip 的客户端工厂注册（只在物理客户端加载）。
 *
 * <p>物品侧 {@code WhirlwindLauncherItem#getTooltipImage} 返回
 * {@link WhirlwindLauncherTooltip} 数据对象；这里把「数据对象 → 客户端绘制」的工厂注册给原版。
 * 没有这一行，{@code ClientTooltipComponent.create(TooltipComponent)} 会对未知类型抛
 * {@code IllegalArgumentException: Unknown TooltipComponent}。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherTooltipClient {

	private WhirlwindLauncherTooltipClient() {
	}

	@SubscribeEvent
	public static void onRegisterTooltipFactories(RegisterClientTooltipComponentFactoriesEvent event) {
		event.register(WhirlwindLauncherTooltip.class, ClientWhirlwindLauncherTooltip::new);
	}
}
