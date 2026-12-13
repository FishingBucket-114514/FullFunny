package full_funny.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

import full_funny.FullFunnyMod;
import full_funny.client.gui.WhirlwindLauncherScreen;
import full_funny.world.inventory.WhirlwindLauncherMenus;

/**
 * 「旋风发射器 GUI」的 {@code Screen} 注册（客户端专用）。
 *
 * <h2>为什么单独一个类，而不是塞进 MCreator 的 {@code FullFunnyModScreens}</h2>
 * 那个文件头上写着「{@code MCreator note: This file will be REGENERATED on each build.}」——
 * 往里加一行下次重生成就没了。这里用同一个事件
 * （{@link RegisterMenuScreensEvent}，NeoForge 1.21 的菜单界面注册点）
 * 自己的类里注册，效果与「往那行下面加一句 {@code event.register(...)}」完全一样。
 *
 * <p>{@code value = Dist.CLIENT} 保证这个类（以及它引用的
 * {@link WhirlwindLauncherScreen}）在<b>专用服务端</b>上永远不会被加载 ——
 * 专用服务端没有 {@code net.minecraft.client} 那些类，这是必须的隔离。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class WhirlwindLauncherScreens {

	private WhirlwindLauncherScreens() {
	}

	@SubscribeEvent
	public static void onRegisterScreens(RegisterMenuScreensEvent event) {
		event.register(WhirlwindLauncherMenus.menuType(), WhirlwindLauncherScreen::new);
	}
}
