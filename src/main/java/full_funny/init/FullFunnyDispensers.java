package full_funny.init;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.DispenserBlock;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.RegisterEvent;

import full_funny.FullFunnyMod;
import full_funny.entity.DiscDispenseBehavior;

/**
 * <b>让发射器能发射飞盘</b>（玩家要求）。
 *
 * <h3>★ 为什么不再用 {@code FMLCommonSetupEvent}</h3>
 * <p>最初这一条是挂在 {@code FMLCommonSetupEvent} 上的，但那个事件在 26.1.2 <b>已经不再派发</b>：
 * 反编译启动用的 {@code fancymodloader/loader/11.0.13} 可以看到，加载器只构造
 * {@code FMLConstructModEvent}，其余生命周期事件（CommonSetup / ClientSetup / LoadComplete /
 * InterModEnqueue）的类虽然还在、但没有任何地方 new 出来派发。
 * 于是那段注册代码从来没执行过，发射器里放飞盘只会按默认行为把盘当掉落物弹出来
 * （玩家报的「发射器无法发射飞盘」）。
 *
 * <p>现在改挂 {@link RegisterEvent} 的 <b>ITEM 那一轮</b>：
 * <ol>
 *   <li>它在 26.1.2 确实会派发（游戏规则也是靠它注册的，见 {@code BlackHoleGameRule}）；</li>
 *   <li>这一轮里 {@code DeferredRegister} 自己的监听器先跑完（它是在
 *       {@code FullFunnyModItems.REGISTRY.register(...)} 时就挂上去的，比这里早），
 *       所以物品的 {@link DeferredHolder} 已经绑定，可以安全 {@code get()}。</li>
 * </ol>
 *
 * <p>具体发射逻辑（0.25 倍射程 + 回程飞回发射器）见 {@link DiscDispenseBehavior}。
 */
public final class FullFunnyDispensers {

	/** 注册是否已经做过（{@link RegisterEvent} 会为每个注册表各派发一次，这里只认第一次 ITEM）。 */
	private static boolean installed;

	private FullFunnyDispensers() {
	}

	/** 在 mod 构造阶段调用一次（必须在物品的 {@code DeferredRegister} 之后）。 */
	public static void register(IEventBus modEventBus) {
		modEventBus.addListener(RegisterEvent.class, event -> {
			if (!Registries.ITEM.equals(event.getRegistryKey())) {
				return;
			}
			install();
		});
		// ★ 兜底：万一 ITEM 那一轮里 holder 还没绑定（换版本后监听器顺序可能变），
		//   开服时再补一次。发射器注册表只是个静态 Map，晚一点注册完全不影响使用
		//   （它只在「红石激活发射器」时被读）。已经注册成功时 install() 直接返回。
		net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
				net.neoforged.neoforge.event.server.ServerStartedEvent.class, event -> install());
	}

	private static void install() {
		if (installed) {
			return;
		}
		DiscDispenseBehavior behavior = DiscDispenseBehavior.INSTANCE;
		java.util.List<DeferredHolder<Item, ? extends Item>> discs = java.util.List.of(
				FullFunnyModItems.COPPER_THROWING_DISC,
				FullFunnyModItems.IRON_THROWING_DISC,
				FullFunnyModItems.GOLDEN_THROWING_DISC,
				FullFunnyModItems.DIAMOND_THROWING_DISC,
				FullFunnyModItems.NETHERITE_THROWING_DISC,
				FullFunnyModItems.ENDER_THROWING_DISC,
				FullFunnyModItems.SCULK_THROWING_DISC,
				FullFunnyModItems.MACE_THROWING_DISC);
		int count = 0;
		int expected = 0;
		for (DeferredHolder<Item, ? extends Item> holder : discs) {
			if (holder == null) {
				continue;
			}
			expected++;
			if (!holder.isBound()) {
				continue;
			}
			DispenserBlock.registerBehavior(holder.get(), behavior);
			count++;
		}
		FullFunnyMod.LOGGER.info("[disc-dispenser] 已为 {} 种飞盘注册发射器行为（共 {} 种）", count, expected);
		// ★ 只有<b>全部</b>注册成功才锁定，否则留着下一次（ServerStartedEvent / 重载）再补。
		//   旧代码是 count > 0 就锁死：只要有一个 holder 还没绑定，那个飞盘就永远注册不上，
		//   而日志仍然打印「已为 N 种注册」，看起来一切正常 —— 玩家那边就是「发射器不发射」。
		if (count >= expected && expected > 0) {
			installed = true;
		}
	}
}
