package full_funny.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.BlockEvent;

import full_funny.FullFunnyMod;

/**
 * 「旋风发射器」占位区保护规则（玩家要求）：
 * <ul>
 *   <li>不能在发射器<b>碰撞箱所在的位置</b>放置方块；</li>
 *   <li>不能在发射器碰撞箱内生成生物 / 实体，<b>包括另一个旋风发射器</b>。</li>
 * </ul>
 *
 * <p><b>例外：玩家扔出的风弹。</b>它要在「贴脸扔」时也能生成出来，交给
 * {@link WhirlwindLauncherWindRefill} 的扫掠 / 命中兜底补风；如果在这里就被取消，
 * 玩家看到的就是「风弹消失了、不透明度也没回」。发射器自己射出的风弹带
 * {@code LAUNCHED_TAG}，仍按普通实体处理。
 *
 * <p>两条 NeoForge 事件，只作用于服务端：
 * <ul>
 *   <li>{@link BlockEvent.EntityPlaceEvent} —— 实体放方块时触发，目标格与任一发射器碰撞箱相交则取消；</li>
 *   <li>{@link EntityJoinLevelEvent} —— 任何实体进入世界时触发（刷怪 / 刷怪蛋 / summon / 我们的放置逻辑都走这里），
 *       碰撞箱与已存在的发射器相交则取消。用 {@code loadedFromDisk()} 排除读档载入的实体，
 *       否则读档时会把世界里已有的实体全部清掉。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherZone {

	private WhirlwindLauncherZone() {
	}

	/** 给定碰撞箱是否与场上任一「旋风发射器」相交（except 用于排除事件自身的实体）。 */
	private static boolean hitsLauncher(Level level, AABB box, Entity except) {
		for (WhirlwindLauncherEntity launcher : level.getEntitiesOfClass(WhirlwindLauncherEntity.class, box)) {
			if (launcher != except && launcher.isAlive()) {
				return true;
			}
		}
		return false;
	}

	/** 禁止在发射器碰撞箱所在位置放方块。 */
	@SubscribeEvent
	public static void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
		if (!(event.getLevel() instanceof Level level) || level.isClientSide()) {
			return;
		}
		if (hitsLauncher(level, new AABB(event.getPos()), null)) {
			event.setCanceled(true);
			// ★ 本单第 3 条：取消之后必须把「客户端预测性扣掉的那一个物品」同步回去，
			//   否则玩家会看到手里少了一个（服务端其实没扣）。原因与做法见 resyncPlacerInventory。
			resyncPlacerInventory(event.getEntity());
			FullFunnyMod.LOGGER.debug("[whirlwind_launcher] blocked block placement inside launcher box: {}", event.getPos());
		}
	}

	/**
	 * <b>★ 本单第 3 条：「方块没放下去，但生存模式里物品少了一个」的真正原因与修法。</b>
	 *
	 * <h3>为什么必须在这里补一次物品栏同步（客户端预测，不是服务端扣的）</h3>
	 * 顺着 1.21.1 的真实调用链读下来（{@code neoforge-21.1.216-sources.jar}），
	 * 一次「手持方块右键」在两端走的是<b>两段不同的代码</b>：
	 * <pre>
	 * 服务端 ServerGamePacketListenerImpl#handleUseItemOn
	 *   → ServerPlayerGameMode#useItemOn
	 *     → ItemStack#useOn                                        （ItemStack.java:357-362）
	 *       → CommonHooks.onPlaceItemIntoWorld                      （服务端才走这一支）
	 *           size = stack.getCount()                             （先记下数量）
	 *           ret  = item.useOn(ctx) → BlockItem#place             （摆方块 + itemstack.consume(1) 扣掉一个）
	 *           stack.setCount(size)                                （★ 先把数量还原回去）
	 *           EventHooks.onBlockPlace(...) → BlockEvent.EntityPlaceEvent   ← 本类在这里取消
	 *           if (eventResult) { ret = FAIL; 逐块 restore 快照 }   （★ 方块回滚）
	 *           else            { stack.setCount(newSize) }          （没被取消才真的扣）
	 *         ⇒ 服务端被取消时：方块回滚、stack 数量是 size（**没扣**）
	 *
	 * 客户端 MultiPlayerGameMode#performUseItemOn
	 *     → ItemStack#useOn                                        （ItemStack.java:360-361）
	 *       → 「客户端不走 onPlaceItemIntoWorld」，直接 onItemUse → BlockItem#place
	 *           placeBlock(level, ...)                             （本地预测摆上方块）
	 *           itemstack.consume(1, player)                       （★ 本地就把手里的数量 -1 了，没有任何还原）
	 * </pre>
	 * 也就是说：<b>服务端的物品栏从头到尾没少</b>，少的是<b>客户端预测出来的那一份</b>。
	 * 而服务端既不会因为这次操作改动自己的槽位，{@code AbstractContainerMenu#broadcastChanges()}
	 * 里那句「槽位和 remoteSlots 不同才发包」就永远不成立（服务端两者都没变）
	 * ⇒ 客户端那个「-1」不会被纠正，玩家看到的就是「方块没放上、东西却没了」。
	 *
	 * <h3>为什么选 {@code inventoryMenu.broadcastFullState()}</h3>
	 * 三个候选，逐一对照 1.21.1 源码（{@code AbstractContainerMenu.java}）：
	 * <ul>
	 *   <li>{@code broadcastChanges()} —— <b>无效</b>。它只在
	 *       {@code slots.get(i)} 与 {@code remoteSlots.get(i)} 不同时才
	 *       {@code synchronizeSlotToRemote}；服务端这边两处都没变，转发 0 个包。</li>
	 *   <li>{@code slotsChanged(container)} —— <b>无效</b>。{@code AbstractContainerMenu#slotsChanged}
	 *       是空实现，{@code InventoryMenu} 也没有覆盖它；它只用来通知监听者「容器变了」。</li>
	 *   <li>{@code broadcastFullState()} —— <b>有效且最小</b>。它把每个槽位的
	 *       {@code remoteSlots} 重新对齐成服务端的真实内容，再走
	 *       {@code synchronizer.sendInitialData(...)} → {@code ClientboundContainerSetContentPacket}
	 *       （{@code ServerPlayer#initMenu} 里注册的 synchronizer，带 {@code incrementStateId()}），
	 *       客户端 {@code initializeContents} 会用服务端的真实数量整体覆盖本地预测值。</li>
	 * </ul>
	 * 选它的另一个理由是「不猜手」：{@link BlockEvent.EntityPlaceEvent} 里<b>没有</b>「用的是哪只手」这个信息，
	 * 只做主手 / 副手两个 {@code ClientboundContainerSetSlotPacket} 就得两只手都发（还得自己算
	 * {@code 36 + selected} 这种槽位下标，槽位布局一变就错）；而一次全量状态包
	 * （46 个槽位、一次右键一次）既覆盖两只手，又把「预测性扣减」可能带出的其它偏差一起抹平。
	 * 代价只是一次右键一个包，且只在「真的被本类取消」时才发。
	 *
	 * <p><b>前提（真实玩家一定满足）</b>：{@code broadcastFullState()} 只有在菜单装了
	 * synchronizer 时才真的发包，而那个 synchronizer 是 {@code PlayerList#placeNewPlayer}
	 * （以及 {@code respawn}）调用 {@code ServerPlayer#initInventoryMenu()} 时装上的 ——
	 * 任何真的连进服务器的玩家都会经过这一步。自检里的假玩家是直接 {@code new} 出来的，
	 * 必须自己补一句 {@code initInventoryMenu()}（否则 synchronizer 为 null、
	 * {@code broadcastFullState()} 静默地一个包都不发 —— 第一版自检就是这么误判的）。
	 *
	 * <p>创造模式直接跳过：{@code BlockItem#place} 里的 {@code itemstack.consume(1, player)} 对
	 * {@code hasInfiniteMaterials()} 的玩家不改数量，客户端也不会预测出 -1，没必要多发一个包。
	 */
	private static void resyncPlacerInventory(Entity placer) {
		if (!(placer instanceof ServerPlayer player)) {
			return;
		}
		if (player.hasInfiniteMaterials()) {
			return;
		}
		player.inventoryMenu.broadcastFullState();
	}

	/** 禁止生物 / 实体（含另一个旋风发射器）生成在发射器碰撞箱内。 */
	@SubscribeEvent
	public static void onEntityJoin(EntityJoinLevelEvent event) {
		Level level = event.getLevel();
		if (level.isClientSide() || event.loadedFromDisk()) {
			return;
		}
		Entity entity = event.getEntity();
		// ★★ 玩家绝对不能拦（这是个会让存档彻底进不去的坑）：
		//   玩家登录时如果正好站在 / 贴着发射器，取消 EntityJoinLevelEvent 就等于「这个人没进世界」——
		//   服务端不会给他登记区块、也不会发区块，客户端永远停在「正在加载地形」；
		//   随后第一个 move 包还会在 ChunkMap#move → DistanceManager#removePlayer 里
		//   NPE（playersPerChunk 里根本没有这个玩家）。实测日志：
		//   "blocked entity spawn inside launcher box: entity.minecraft.player" 之后 0.1 秒就是那个 NPE。
		//   本规则目的是「别让生物 / 发射器塞进碰撞箱」，玩家自己走进来是正常玩法，必须放行。
		if (entity instanceof Player) {
			return;
		}
		// ★ 玩家扔出的风弹例外：它必须在「贴脸扔」时也能生成出来，
		//   否则还没轮到 WhirlwindLauncherWindRefill 的 Pre-tick 扫掠就被这里取消，
		//   玩家看到的就是「风弹消失了、不透明度也没回」。
		//   发射器自己射出的风弹带 LAUNCHED_TAG（它们本来也不该被当成补风），
		//   仍然按占位区规则处理；玩家扔的没有 tag，放行给补风逻辑。
		if (entity instanceof WindCharge && !WhirlwindLauncherFiring.isLaunchedByLauncher(entity)) {
			return;
		}
		// ★ 原版发射器行为（水桶 / 打火石 / 船 / 刷怪蛋…）在输出点生成实体时，
		//   经常会先与发射器碰撞箱重叠一瞬。这个极短窗口由 WhirlwindLauncherFiring
		//   在调用原版行为前打开；这里放行，否则原版效果会被占位区保护取消，
		//   玩家看到的就是「东西用了，但效果没出现」。
		if (WhirlwindLauncherFiring.isVanillaDispenseSpawnBypassActive()) {
			return;
		}
		if (hitsLauncher(level, entity.getBoundingBox(), entity)) {
			event.setCanceled(true);
			FullFunnyMod.LOGGER.debug("[whirlwind_launcher] blocked entity spawn inside launcher box: {}", entity.getType());
		}
	}
}