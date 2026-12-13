package full_funny.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import full_funny.FullFunnyMod;
import full_funny.util.DiscManualTarget;
import full_funny.util.DiscOrbit;

/**
 * <b>环绕形态的生命周期</b>：什么时候收回、什么时候补回来。
 *
 * <p>玩家定的口径：
 * <ul>
 *   <li><b>死亡</b>：物品会掉在地上，先清组件再让它掉 —— 不然地上那枚图标永远是「空盘」，
 *       别人捡起来也放不出去；</li>
 *   <li><b>退出 / 换维度 ⇒ 保留状态</b>（「冲进游戏保留物品状态」）：退出时<b>不清组件</b>，
 *       实体自己会因为主人离线而消失；再次上线（或到新维度）由
 *       {@link DiscOrbit#restoreAll} 按组件把环绕体补回来，玩家不用重新放；</li>
 *   <li><b>移动 / 复制物品 ⇒ 不切换形态</b>：同一个 orbit id 允许多份物品同时带着组件
 *       （复制品、搬格子都不动它）；</li>
 *   <li><b>丢弃 / 转移到别的容器</b>：这两条才取消绑定（清组件 + 收回环绕体）。
 *       丢弃在物品 / 三叉戟的事件里处理，转移到容器走
 *       {@link DiscOrbit#cancelBindingsInOpenContainers}。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class OrbitLifecycleEvents {

	private OrbitLifecycleEvents() {
	}

	@SubscribeEvent
	public static void onDeath(LivingDeathEvent event) {
		if (event.getEntity() instanceof ServerPlayer player) {
			DiscOrbit.recallAll(player);
		}
	}

	/**
	 * 上线：把存档里还带着 {@code orbit_deployed} 的物品重新放回环绕。
	 *
	 * <p>★ 这里不再「退出即收回」：玩家要求重进游戏保留跟随状态，所以退出时组件留在物品上，
	 * 实体自身会在主人离线后消失，上线再按组件重建。
	 */
	@SubscribeEvent
	public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
		if (event.getEntity() instanceof ServerPlayer player) {
			DiscOrbit.restoreAll(player);
		}
	}

	@SubscribeEvent
	public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
		if (event.getEntity() instanceof ServerPlayer player) {
			// 跟着去新维度（旧维度那一枚会因 level 不匹配自己收回）
			DiscOrbit.restoreAll(player);
		}
	}

	/**
	 * <b>切换到别的容器</b>（箱子 / 其它模组的方块）：把放进去的环绕物品取消绑定。
	 *
	 * <p>关菜单时扫一遍是最省事也最准的时机 —— 这时玩家已经把物品留在容器槽里，
	 * 而玩家自己的背包槽（含光标上的那一叠）不算「转移」，照旧不切换形态。
	 * tick 里也有一道兜底，覆盖「放进去后一直不关菜单」的情况。
	 */
	@SubscribeEvent
	public static void onContainerClose(PlayerContainerEvent.Close event) {
		if (event.getEntity() instanceof ServerPlayer player) {
			DiscOrbit.cancelBindingsInOpenContainers(player);
		}
	}

	/**
	 * <b>切换游戏模式</b>（玩家要求）：创造出太多跟随物后切回生存 / 冒险，
	 * 立刻把超出的收回，直到占用点数 ≤ 配置上限（默认 3）。创造模式本身不受限。
	 *
	 * <p>★ <b>切成旁观者 ⇒ 自动取消所有目标</b>（玩家要求）：点名表、取消表、
	 * 以及每一枚跟随物自身记住的粘滞 / 临时锁定全部清空，描边也当场撤掉。
	 * 旁观只是观察，不该继续锁定谁、更不该隔空打人；切回生存后重新按规则索敌。
	 *
	 * <p>★ 旁观<b>不</b>收回跟随体本身：状态物品的绑定不动，跟随体只按主人状态隐藏
	 * （见 {@code OrbitingDiscEntity#setInvisible}）。
	 */
	@SubscribeEvent
	public static void onGameModeChange(PlayerEvent.PlayerChangeGameModeEvent event) {
		if (event.getNewGameMode() == GameType.SPECTATOR
				&& event.getEntity() instanceof ServerPlayer spectator) {
			DiscManualTarget.clearAll(spectator);
			DiscOrbit.cancelAllTargets(spectator);
			return;
		}
		// 创造与旁观都不收回：旁观只是观察，不该改绑定状态。
		if (event.getNewGameMode() == GameType.CREATIVE || event.getNewGameMode() == GameType.SPECTATOR) {
			return;
		}
		if (event.getEntity() instanceof ServerPlayer player) {
			DiscOrbit.recallExcess(player);
		}
	}

	/**
	 * 每 20 刻扫一次：
	 * <ol>
	 *   <li><b>补回环绕体</b>（{@link DiscOrbit#restoreAll}）—— 幂等，已经在飞就跳过。
	 *       放在 tick 里跑而不是只在登录事件里跑，是因为登录那一瞬间玩家可能还没进玩家列表
	 *       （{@code getOwner()} 取不到人，实体建了也会立刻自毁），玩家就会看到「一进游戏
	 *       飞盘就变回非跟随形态」。现在进来之后 20 刻内一定会补上；</li>
	 *   <li><b>收回超出背包件数的环绕体</b>（{@link DiscOrbit#recallExcess}）—— 背包物品减少的兜底；</li>
	 *   <li><b>别的容器里的环绕物品取消绑定</b>（{@link DiscOrbit#cancelBindingsInOpenContainers}）。</li>
	 * </ol>
	 *
	 * <p>★ 不再扫「复制品 / 幽灵部署」：玩家要求移动、复制都<b>不切换形态</b>，
	 * 同 id 多份照旧带着组件，不再被自动清掉。
	 */
	@SubscribeEvent
	public static void onPlayerTick(PlayerTickEvent.Post event) {
		if (!(event.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		// ★ 旁观者兜底（玩家要求「切旁观者后自动取消所有目标」）：
		//   模式切换事件只在 /gamemode 时派发，以旁观身份登录、被服务器
		//   {@code /spectate} 拉进别人视角这些路径不会走那条事件 ——
		//   每 20 刻补一次，代价是遍历这名玩家附近的跟随物（通常 < 10 个）。
		if (player.isSpectator()) {
			if (player.tickCount % 20 == 0) {
				DiscManualTarget.clearAll(player);
				DiscOrbit.cancelAllTargets(player);
			}
			return;
		}
		if (player.tickCount % 20 == 0) {
			DiscOrbit.restoreAll(player);
			DiscOrbit.recallExcess(player);
			DiscOrbit.cancelBindingsInOpenContainers(player);
		}
	}
}
