package full_funny.world.inventory;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.RegisterEvent;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器 GUI」的 {@link MenuType} 注册。
 *
 * <h2>为什么不用 MCreator 的 {@code FullFunnyModMenus}</h2>
 * 那个文件和 {@code FullFunnyModScreens} 一样带着
 * 「{@code MCreator note: This file will be REGENERATED on each build.}」——
 * 往里加一行，下次用 MCreator 生成就会被抹掉（本工程已经有一批手写内容靠的是「不再整体重生成」，
 * 没必要再多欠一笔）。这里用 NeoForge 原生的 {@link RegisterEvent} 就地注册：
 * 注册时机、注册表、ID 与用 {@code DeferredRegister} 完全等价（{@code DeferredRegister} 内部
 * 也是挂在这个事件上的），只是不需要拿到 mod 事件总线。
 *
 * <p>菜单类型 ID = {@code full_funny:whirlwind_launcher}，与实体 / 物品同名（同一套语义）。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherMenus {

	/** 菜单类型 ID（也是 GUI 的注册名）。 */
	public static final String MENU_NAME = "whirlwind_launcher";

	private static MenuType<WhirlwindLauncherMenu> menuType;

	private WhirlwindLauncherMenus() {
	}

	/** 注册好的菜单类型。只会在注册完成之后被用到（开 GUI 都是运行期的事）。 */
	public static MenuType<WhirlwindLauncherMenu> menuType() {
		if (menuType == null) {
			throw new IllegalStateException("full_funny:whirlwind_launcher 的 MenuType 还没注册（RegisterEvent 还没跑）");
		}
		return menuType;
	}

	@SubscribeEvent
	public static void onRegister(RegisterEvent event) {
		event.register(Registries.MENU, Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, MENU_NAME), () -> {
			// IMenuTypeExtension.create 就是 MCreator 给菜单用的那个工厂：
			// 它把「(id, 玩家背包, 网络附加数据)」三参构造登记进 MenuType，
			// 于是服务端 openMenu 时写进 buffer 的东西，客户端也能原样读出来（见 WhirlwindLauncherMenu 的两个构造）。
			MenuType<WhirlwindLauncherMenu> type = IMenuTypeExtension.create(WhirlwindLauncherMenu::new);
			menuType = type;
			return type;
		});
	}
}
