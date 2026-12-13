package full_funny.util;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;

/**
 * <b>「我右键」索敌方式</b>：玩家潜行右键点过的生物。
 *
 * <p>配置里的「主动索敌方式」（{@code seek_mode}）有三种：
 * <ul>
 *   <li>{@link full_funny.FullFunnyConfig.DiscSeekMode#LOOK}：主人<b>准星指向</b>的生物
 *       —— 这种模式只看准星，不做点名 / 取消（移开视线就自动丢失目标）；</li>
 *   <li>{@link full_funny.FullFunnyConfig.DiscSeekMode#CLICK}（默认）：主人<b>潜行右键点过</b>的生物 —— 就是这里记的；</li>
 *   <li>{@link full_funny.FullFunnyConfig.DiscSeekMode#TARGET_ME}：攻击以主人为攻击目标的生物。</li>
 * </ul>
 *
 * <p>为什么要单独记一份：环绕飞盘是<b>每 10 刻</b>才去问一次「打谁」，而点名只是按下右键的那一瞬间。
 * 把「点过谁」记成标记，索敌时来取。
 *
 * <p><b>手势</b>：潜行 + 右键。<b>再次潜行右键「已经手动点名过」的同一只 ⇒ 取消标记</b>；
 * 如果那只是<b>飞盘自己锁定</b>的（玩家还没手动点名），右键是<b>把它锁定成点名目标</b>，
 * 不会取消索敌（玩家反馈的 bug，见 {@code DiscTargetClient#handleRightClick}）。
 * <b>取消之后再潜行右键它 ⇒ 恢复索敌</b>（{@link #releaseSuppressed}），
 * 玩家自己动手打它也会恢复（{@link #releaseIfAttacked}）—— 取消不能是单向门。
 * 这个手势由客户端判定（见 {@code DiscTargetClient}），随后通过
 * {@link full_funny.network.DiscMarkMessage} 把最终状态同步到这里 ——
 * 客户端会把这次右键<b>整段吞掉</b>（不打开村民界面、不喂食、不收回环绕中的飞盘），
 * 所以服务端收不到 {@code PlayerInteractEvent}，不能再靠事件监听。
 *
 * <p><b>资格</b>：手里拿着飞盘 / 三叉戟，或者<b>已经有盘在环绕</b>
 * （环绕形态下玩家通常一手武器，要求先掏盘才能点名在战斗里做不到）。
 * 没拿盘时额外放过<b>村民 / Allay</b>这类「右键即交互」的目标。
 *
 * <p>同一时刻只留<b>一只</b>：再点另一只就覆盖，旧的描边随之消失。
 * <b>标记不会自己过期</b>（玩家要求去掉原来的 10 秒时限）：
 * 只有三种情况会丢——目标死了 / 被取消点名 / <b>走出跟随物的索敌范围</b>。
 * 最后一条同时会让描边消失、飞盘立刻回去重新索敌。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class DiscManualTarget {

	/**
	 * 「刚刚用潜行+右键点名过目标」的玩家标记（UUID → 到期 tick）。
	 *
	 * <p>玩家要求：潜行+右键<b>对着生物</b>时，设定攻击目标的优先级
	 * <b>高于</b>切换跟随形态。所以点名成功后打这个标记，
	 * 物品的 {@code use()} 见到标记就<b>不切形态、不发射</b>，
	 * 避免两个动作同时发生。
	 */
	private static final java.util.Map<java.util.UUID, Long> POINT_GUARD = new java.util.concurrent.ConcurrentHashMap<>();

	/** 守卫宽度（刻）：足够覆盖同一次右键的 use() 调用。 */
	private static final long POINT_GUARD_TICKS = 5L;

	/** 标记「这名玩家刚点了名」。 */
	public static void markManualTargetJustNow(java.util.UUID playerId, long gameTime) {
		if (playerId != null) {
			POINT_GUARD.put(playerId, gameTime + POINT_GUARD_TICKS);
		}
	}

	/** 这名玩家刚刚是不是点过名（是 ⇒ use() 应当跳过切形态 / 发射）。 */
	public static boolean pointedJustNow(net.minecraft.world.entity.player.Player player) {
		if (player == null) {
			return false;
		}
		Long until = POINT_GUARD.get(player.getUUID());
		if (until == null) {
			return false;
		}
		if (player.level().getGameTime() > until) {
			POINT_GUARD.remove(player.getUUID());
			return false;
		}
		return true;
	}


	/**
	 * 玩家 UUID → 他点名的目标实体 UUID。
	 *
	 * <p>单槽：同一时刻只有一只（再点另一只就覆盖）。
	 */
	private static final Map<UUID, UUID> MARKED = new HashMap<>();

	/**
	 * 玩家 UUID → 他<b>潜行右键取消</b>掉的若干目标实体 UUID。
	 *
	 * <p>取消手势只在<b>「我右键 / 对我索敌」</b>模式存在（「我观看」不看即取消，不需要手势）：
	 * <ul>
	 *   <li>我右键：点过名的目标再右键一次 ⇒ 取消；自动锁定的目标第一次右键是「锁定」，不取消；</li>
	 *   <li>对我索敌：右键当前锁定目标 ⇒ 取消。</li>
	 * </ul>
	 * 取消后把它的 UUID 记到这里，
	 * {@link full_funny.entity.OrbitingDiscEntity#findTarget} 选目标时会跳过被抑制的那几只，
	 * 于是描边消失、飞盘换目标。
	 *
	 * <p>★ 从「单槽」改成<b>集合</b>：以前再点名另一只会把整张表清空，被取消的那只
	 * 立刻又变回可选目标；现在每只独立记，取消谁就只是那一只。
	 *
	 * <p>★ <b>取消是可逆的</b>（玩家反馈「取消索敌后无法再次索敌」）：
	 * 三种情况会解除 ——
	 * <ol>
	 *   <li>再潜行右键它（客户端会发一次点名包，{@link #applyMark} 里精确解除这一只）；</li>
	 *   <li>玩家<b>亲手动过手</b>（{@code lastHurtMob}，见 {@link #releaseIfAttacked}）——
	 *       「我都打它了，当然要帮我打」；</li>
	 *   <li>它死了 / 走出索敌范围（{@link #pruneSuppressed}）。</li>
	 * </ol>
	 */
	private static final Map<UUID, Set<UUID>> SUPPRESSED = new HashMap<>();

	private DiscManualTarget() {
	}

	/**
	 * 客户端同步过来：潜行右键取消了一个目标（{@code entityId < 0} = 清空抑制）。
	 */
	public static void applySuppress(ServerPlayer player, int entityId) {
		UUID playerId = player.getUUID();
		if (entityId < 0) {
			SUPPRESSED.remove(playerId);
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			return;
		}
		Entity entity = level.getEntity(entityId);
		if (!(entity instanceof LivingEntity living)) {
			return;
		}
		// 取消目标时，它通常正是点名目标：一并清掉标记，保证飞盘不会又从「点名」这条优先
		// 级把它捡回来（用户要的是「不再打它」）。
		if (living.getUUID().equals(MARKED.get(playerId))) {
			MARKED.remove(playerId);
		}
		SUPPRESSED.computeIfAbsent(playerId, key -> new HashSet<>()).add(living.getUUID());
	}

	/** 解除对<b>这一只</b>的抑制（不影响其它被取消的目标）。 */
	public static void releaseSuppressed(Player player, LivingEntity target) {
		if (player == null || target == null) {
			return;
		}
		releaseSuppressed(player.getUUID(), target.getUUID());
	}

	private static void releaseSuppressed(UUID playerId, UUID targetId) {
		Set<UUID> set = SUPPRESSED.get(playerId);
		if (set == null) {
			return;
		}
		set.remove(targetId);
		if (set.isEmpty()) {
			SUPPRESSED.remove(playerId);
		}
	}

	/**
	 * 玩家<b>亲手打了</b>这只被取消的目标 ⇒ 立即解除抑制。
	 *
	 * <p>玩家反馈「取消索敌后无法再次索敌」：以前取消只在「目标死亡 / 走出范围」时才解除，
	 * 一旦取消过就再也打不了它。现在只要玩家自己动手砍它（{@code lastHurtMob}），
	 * 就当作「我要打它」，飞盘立刻恢复索敌 —— 这比任何手势都直观。
	 */
	public static void releaseIfAttacked(ServerPlayer player) {
		if (player == null) {
			return;
		}
		Set<UUID> set = SUPPRESSED.get(player.getUUID());
		if (set == null || set.isEmpty()) {
			return;
		}
		// ★ 必须带时效：原版 lastHurtMob 永久有效，不加时间窗的话
		//   「很久以前砍过它一次」会让抑制永远解不掉，取消索敌就变成永久的（见 OwnerRecentAttack）。
		LivingEntity hurt = OwnerRecentAttack.recentlyAttacked(player);
		if (hurt != null && set.contains(hurt.getUUID())) {
			releaseSuppressed(player.getUUID(), hurt.getUUID());
		}
	}

	/** 这只生物是不是被这名玩家潜行右键取消过（索敌时要跳过）。 */
	public static boolean isSuppressed(ServerPlayer player, LivingEntity target) {
		// ★ LOOK（我观看）模式没有「取消索敌」：视线移开就已经丢目标，
		//   残留的抑制也一律忽略，免得切换模式后飞盘看着它却不肯打。
		if (full_funny.FullFunnyConfig.discSeekMode()
				== full_funny.FullFunnyConfig.DiscSeekMode.LOOK) {
			return false;
		}
		Set<UUID> set = SUPPRESSED.get(player.getUUID());
		return set != null && set.contains(target.getUUID());
	}

	private static void clearSuppressed(Player player) {
		if (player != null) {
			SUPPRESSED.remove(player.getUUID());
		}
	}

	/**
	 * 客户端同步过来的<b>最终状态</b>：{@code entityId < 0} ⇒ 取消点名，否则点名这一只。
	 *
	 * <p>不合法的目标（死了 / 打不了 / 玩家根本没资格点名）会被静默忽略并清掉标记。
	 *
	 * <p>★ 处理完无论成败都回一条 {@link full_funny.network.DiscMarkAckMessage}：
	 * 手势与「我以为点中了谁」都在客户端，服务端有一批客户端算不出来的否决条件，
	 * 不回执的话两端会各说各话 —— 玩家再右键同一只就会走进「取消」分支，
	 * 表现就是<b>「取消索敌后再也锁不上它」</b>。
	 */
	public static void applyMark(ServerPlayer player, int entityId) {
		UUID playerId = player.getUUID();
		if (entityId < 0) {
			MARKED.remove(playerId);
			acknowledge(player, -1);
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			acknowledge(player, -1);
			return;
		}
		Entity entity = level.getEntity(entityId);
		if (!(entity instanceof LivingEntity living) || !canMark(player, living)) {
			MARKED.remove(playerId);
			acknowledge(player, -1);
			return;
		}
		// 玩家主动点了一只新目标 ⇒ 之前「取消攻击目标」的抑制作废 —— 但<b>只解除这一只</b>：
		// 别的被他取消过的怪仍然不该被捡回来（见 SUPPRESSED 的说明）。
		releaseSuppressed(playerId, living.getUUID());
		MARKED.put(playerId, living.getUUID());
		acknowledge(player, living.getId());
	}

	/** 把点名结果回执给客户端（{@code -1} = 现在没有点名目标）。 */
	private static void acknowledge(ServerPlayer player, int entityId) {
		net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
				new full_funny.network.DiscMarkAckMessage(entityId));
	}

	/**
	 * 这一只能不能被点名（服务端判定；客户端的预判见 {@code DiscTargetClient#canMark}）。
	 *
	 * <p>排除<b>本来就打不了的对象</b>：盔甲架、自己的宠物、盟友 —— 服务端
	 * {@code OrbitingDiscEntity#isValidTarget} 也会拒掉它们，让玩家标了却打不了没有意义。
	 */
	private static boolean canMark(ServerPlayer player, LivingEntity living) {
		if (living == player || !living.isAlive() || living.isRemoved()) {
			return false;
		}
		if (living instanceof ArmorStand) {
			return false;
		}
		if (living instanceof OwnableEntity ownable && ownable.getOwner() == player) {
			return false;
		}
		if (living.isAlliedTo(player)) {
			return false;
		}
		boolean inHand = holdingDisc(player);
		// ★ 必须在<b>跟随物的索敌范围内</b>（玩家规格）：没有任何环绕体、
		//   或者目标已经跑出那一圈，都不算可标记。客户端准星用的是同一套判定
		//   （{@code DiscTargetClient#canMark}），保证「准星亮 = 点下去真的会被记下」。
		// ★ 水下目标必须要有跟随三叉戟才允许标记（玩家规则）。
		//   飞盘不下水，标了也没人能打。
		if (DiscOrbit.isUnderwaterTarget(living) && !DiscOrbit.hasOrbitingTrident(player)) {
			return false;
		}
		double radius = DiscOrbit.maxSeekRadius(player);
		if (radius <= 0.0D || living.distanceToSqr(player) > radius * radius) {
			return false;
		}
		// 没有手持飞盘时，放过「右键即交互」的生物：交易 / 给予物品这类动作不该被当成点名。
		if (inHand) {
			return true;
		}
		return !(living instanceof AbstractVillager) && !(living instanceof Allay);
	}

	/**
	 * 取出这名玩家点名的生物（还活着、还在范围内）。
	 *
	 * <p><b>范围取「所有盘里最长的那个」</b>（{@link DiscOrbit#maxSeekRadius}）：
	 * 玩家要求右键点名的口径统一，不因为先问的那枚是短射程飞盘就点不到远处的目标。
	 *
	 * <p><b>跑出范围就彻底丢</b>（玩家要求：标记不再 10 秒自动过期，而是目标走出索敌范围后
	 * 描边消失、飞盘也丢掉这个目标）。所以这里不再「留着标记等它回来」——
	 * 直接清掉，飞盘下一次索敌会重新挑目标。
	 *
	 * @return 没有点名 / 目标已死 / 目标跑出范围 ⇒ {@code null}
	 */
	public static @Nullable LivingEntity resolve(ServerPlayer player) {
		if (player == null || !(player.level() instanceof ServerLevel level)) {
			return null;
		}
		UUID playerId = player.getUUID();
		UUID targetId = MARKED.get(playerId);
		if (targetId == null) {
			return null;
		}
		Entity entity = level.getEntity(targetId);
		if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isRemoved()) {
			MARKED.remove(playerId);
			return null;
		}
		// 水下目标但已经没有任何跟随三叉戟 ⇒ 标记失效
		if (DiscOrbit.isUnderwaterTarget(living) && !DiscOrbit.hasOrbitingTrident(player)) {
			MARKED.remove(playerId);
			return null;
		}
		// 跑出跟随物的索敌半径 ⇒ 描边消失、飞盘丢失目标（不是「留着等它回来」）。
		double radius = DiscOrbit.maxSeekRadius(player);
		if (radius <= 0.0D || living.distanceToSqr(player) > radius * radius) {
			MARKED.remove(playerId);
			return null;
		}
		// 被玩家潜行右键取消过 ⇒ 不再交给飞盘。
		if (isSuppressed(player, living)) {
			return null;
		}
		return living;
	}

	/**
	 * 清掉这名玩家的点名目标。
	 *
	 * <p>用于「目标进水 ⇒ 自动丢失」：进水是一种<b>硬失效</b>，
	 * 不能只靠 {@link #resolve} 返回 null（那样目标出水又会自己回来）。
	 */
	public static void clear(net.minecraft.world.entity.player.Player player) {
		if (player != null) {
			MARKED.remove(player.getUUID());
		}
	}

	/**
	 * <b>把一名玩家的点名目标与「取消抑制」全部清空</b>
	 * （玩家要求：切旁观者模式后自动取消所有目标）。
	 *
	 * <p>为什么不顺手清掉 {@code SUPPRESSED} 就行：抑制表是「我不想打它」的负向记忆，
	 * 旁观回来通常还是不想打；但玩家要求的是「取消所有目标」，所以这里一并清空 ——
	 * 观察完回到游戏时从零开始索敌，不会莫名其妙漏打一只。
	 */
	public static void clearAll(net.minecraft.world.entity.player.Player player) {
		if (player == null) {
			return;
		}
		MARKED.remove(player.getUUID());
		SUPPRESSED.remove(player.getUUID());
	}

	/** 玩家下线时清掉，免得地图里留一堆没人用的 UUID。 */
	@SubscribeEvent
	public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		UUID playerId = event.getEntity().getUUID();
		MARKED.remove(playerId);
		SUPPRESSED.remove(playerId);
	}

	/**
	 * 取消的目标走出索敌范围 / 死亡 ⇒ 自动解除抑制（下次又能打它）。
	 *
	 * <p>每刻由环绕盘 tick 调一次（见 {@code OrbitingDiscEntity#tick}），只对有抑制的玩家做
	 * 一次 UUID → 实体查询，开销可忽略。
	 */
	public static void pruneSuppressed(ServerPlayer player) {
		Set<UUID> set = SUPPRESSED.get(player.getUUID());
		if (set == null || set.isEmpty() || !(player.level() instanceof ServerLevel level)) {
			return;
		}
		double radius = DiscOrbit.maxSeekRadius(player);
		boolean changed = false;
		for (UUID targetId : new HashSet<>(set)) {
			Entity entity = level.getEntity(targetId);
			if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isRemoved()
					|| (radius > 0.0D ? living.distanceToSqr(player) > radius * radius : true)) {
				set.remove(targetId);
				changed = true;
			}
		}
		if (changed && set.isEmpty()) {
			SUPPRESSED.remove(player.getUUID());
		}
	}

	/**
	 * 玩家此刻是不是「手里拿着飞盘 / 三叉戟」。
	 *
	 * <p>这是「我右键」模式的安全阀之一：<b>拿着盘子点</b>必定算点名。
	 * 没拿盘子时由 {@link #canMark} 再看「身上有没有环绕中的盘」，并额外排除村民 / Allay。
	 */
	private static boolean holdingDisc(ServerPlayer player) {
		return isDisc(player.getMainHandItem()) || isDisc(player.getOffhandItem());
	}

	private static boolean isDisc(ItemStack stack) {
		return !stack.isEmpty() && (stack.getItem() instanceof ThrowingDiscItem || stack.getItem() == Items.TRIDENT);
	}
}
