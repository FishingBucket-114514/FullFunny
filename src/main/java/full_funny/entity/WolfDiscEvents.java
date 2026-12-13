package full_funny.entity;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;
import full_funny.util.DiscManualTarget;
import full_funny.util.DiscOrbit;
import full_funny.util.ProjectileImmunity;

/**
 * <b>狼叼盘系统的生命周期与交互</b>（玩家要求）。
 *
 * <ul>
 *   <li><b>加入世界</b>：给每条狼挂上「叼盘 / 掷盘」两条 AI。{@code goalSelector} 不存档，
 *       区块重载后必须补回来，所以放在 {@link EntityJoinLevelEvent} 里（幂等）。</li>
 *   <li><b>取盘</b>：玩家<b>空手 + 潜行 + 右键</b>从叼着盘的生物嘴里把盘拿走。
 *       不是自己驯服的生物会因此记仇、把玩家当成目标；但如果它有主人，
 *       原版的「跟随主人攻击」会再把目标覆盖回去。</li>
 *   <li><b>死亡</b>：嘴里的盘掉出来（不让它跟着尸体一起消失）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WolfDiscEvents {

	/** 已经被我们禁用掉 MOVE 的狼（弱引用：狼卸载后自动清掉，不会泄漏）。 */
	private static final Map<Wolf, Boolean> MOVE_LOCKED = new WeakHashMap<>();

	/** 每条狼上次查「队友共享目标」的时刻（弱引用，节流用）。 */
	private static final Map<Wolf, Long> ALLY_TARGET_CHECK = new WeakHashMap<>();

	/** 每条狼当前跟着跑的「冲锋队友」（弱引用，找到后持续跟随，直到对方停手）。 */
	private static final Map<Wolf, Wolf> PACK_LEADER = new WeakHashMap<>();

	/** 跟随冲锋队友的搜索半径（格）—— 和飞盘射程一致，太远的队友各打各的。 */
	private static final double PACK_RADIUS = 16.0D;

	/** 跟随冲锋队友时的移动速度（比原版追击略快，跟得上）。 */
	private static final double PACK_SPEED = 1.25D;

	/** 「前狼假寐盖以诱敌」：绕到敌人背后多远处埋伏（格）。 */
	private static final double FLANK_DISTANCE = 2.5D;

	private WolfDiscEvents() {
	}

	/** 狼进入世界时补挂 AI（新生成 / 区块重载都会走到，{@link #ensureGoals} 幂等）。 */
	@SubscribeEvent
	public static void onWolfJoin(EntityJoinLevelEvent event) {
		if (event.getLevel().isClientSide()) {
			return;
		}
		if (event.getEntity() instanceof Wolf wolf) {
			ensureGoals(wolf);
		}
	}

	/**
	 * 把两条 Goal 挂到狼身上。
	 *
	 * <p>优先级：
	 * <ul>
	 *   <li>叼盘 <b>3</b>：高于原版追击（4）—— 玩家要求「先去叼盘，别在半路打怪」，
	 *       叼盘期间占住 {@code MOVE} 就不会被近战 AI 抢走；</li>
	 *   <li>掷盘 <b>2</b>：嘴里有盘 + 有目标时同样占 {@code MOVE}，负责拉开距离并投掷，
	 *       从而挡住原版近战（不至于「先咬一口再扔盘」）。</li>
	 * </ul>
	 */
	public static void ensureGoals(Wolf wolf) {
		if (!hasGoal(wolf, WolfFetchDiscGoal.class)) {
			wolf.goalSelector.addGoal(3, new WolfFetchDiscGoal(wolf));
		}
		if (!hasGoal(wolf, WolfThrowDiscGoal.class)) {
			wolf.goalSelector.addGoal(2, new WolfThrowDiscGoal(wolf));
		}
	}

	private static boolean hasGoal(Wolf wolf, Class<?> type) {
		for (WrappedGoal wrapped : wolf.goalSelector.getAvailableGoals()) {
			if (type.isInstance(wrapped.getGoal())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 空手潜行右键取盘。
	 *
	 * <p>用两个交互事件都监听：实体交互在不同路径下会分别走
	 * {@code EntityInteract} / {@code EntityInteractSpecific}（26.1.2 实测两者都会触发，
	 * 但不同来源的点击不一定走同一个），重复触发时第二次嘴里已经空了，自然跳过。
	 */
	@SubscribeEvent
	public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
		if (tryUseDiscInteraction(event.getEntity(), event.getTarget())) {
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
		}
	}

	@SubscribeEvent
	public static void onEntityInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
		if (tryUseDiscInteraction(event.getEntity(), event.getTarget())) {
			event.setCancellationResult(InteractionResult.SUCCESS);
			event.setCanceled(true);
		}
	}

	/**
	 * <b>潜行右键叼盘生物</b>的统一入口。
	 *
	 * <ul>
	 *   <li>手里<b>拿着飞盘</b> ⇒ 把这枚盘塞进它嘴里（玩家要求「潜行右键为狗安装飞盘」）；</li>
	 *   <li>手里<b>空着</b> ⇒ 从它嘴里把盘取走。</li>
	 * </ul>
	 *
	 * @return {@code true} = 这次右键已经被我们用掉了，调用方要取消事件
	 */
	private static boolean tryUseDiscInteraction(net.minecraft.world.entity.Entity entity,
			net.minecraft.world.entity.Entity target) {
		if (!(entity instanceof Player player) || !(target instanceof Mob mob)) {
			return false;
		}
		if (!player.isShiftKeyDown()) {
			return false;
		}
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof ThrowingDiscItem) {
			return tryInstallDisc(player, mob, held);
		}
		if (!held.isEmpty()) {
			return false;
		}
		return tryTakeDisc(player, mob);
	}

	/**
	 * 把手里这枚盘塞进它嘴里。
	 *
	 * <p>只对<b>自己驯服的狼</b>生效（玩家原话是「为狗安装」）；嘴里已经有盘就不覆盖
	 * （想换先潜行空手取出来）。带忠诚的盘塞进去会立刻转成环绕形态 —— 和它自己叼到
	 * 忠诚盘时走同一条路（{@link WolfDiscCarry#tryAutoOrbit}）。
	 */
	private static boolean tryInstallDisc(Player player, Mob mob, ItemStack held) {
		if (!(mob instanceof Wolf wolf) || !wolf.isTame() || !wolf.isOwnedBy(player)) {
			return false;
		}
		if (!wolf.getMainHandItem().isEmpty()) {
			return false;
		}
		if (player.level().isClientSide()) {
			// 客户端只负责「这次右键算被吃掉了」，真正的搬运在服务端。
			return true;
		}
		ItemStack one = held.copyWithCount(1);
		held.shrink(1);
		if (!WolfDiscCarry.tryAutoOrbit(wolf, one)) {
			WolfDiscCarry.putInMouth(wolf, one);
		}
		player.level().playSound(null, wolf.getX(), wolf.getY(), wolf.getZ(),
				SoundEvents.WOLF_SHAKE, SoundSource.NEUTRAL, 0.7F, 1.3F);
		return true;
	}

	/**
	 * 从目标嘴里取盘（调用方已确认「空手 + 潜行」）。
	 *
	 * @return {@code true} = 这次右键已经被我们用掉了，调用方要取消事件
	 */
	private static boolean tryTakeDisc(Player player, Mob mob) {
		ItemStack mouth = mob.getMainHandItem();
		if (!(mouth.getItem() instanceof ThrowingDiscItem)) {
			return false;
		}
		if (mob.level().isClientSide()) {
			// 客户端只负责「这次右键算被吃掉了」，真正的搬运在服务端。
			return true;
		}

		ItemStack taken = mouth.copy();
		mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);

		// 忠诚盘（正在环绕这条生物）要先把环绕体撤掉，否则它会立刻发现「嘴里没盘了」自己消失 ——
		// 结果是玩家拿到盘、地上的环绕体也还在飞一小会儿，看起来像复制。
		String orbitId = full_funny.util.DiscOrbit.deployedId(taken);
		if (!orbitId.isEmpty()) {
			taken.remove(full_funny.init.FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
			if (mob.level() instanceof ServerLevel serverLevel) {
				for (OrbitingDiscEntity orbit : serverLevel.getEntitiesOfClass(OrbitingDiscEntity.class,
						mob.getBoundingBox().inflate(64.0D),
						e -> e.isOwnedBy(mob) && orbitId.equals(e.getOrbitId()))) {
					orbit.beginRecall();
				}
			}
		}

		if (!player.getInventory().add(taken)) {
			player.drop(taken, false);
		}
		mob.level().playSound(null, mob.getX(), mob.getY(), mob.getZ(),
				SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.6F, 1.2F);

		// ★ 玩家要求：非自己驯服的生物被强行取盘会记仇。
		//   如果它有主人，原版 OwnerHurtByTargetGoal / OwnerHurtTargetGoal 会把目标覆盖回主人的目标，
		//   所以这里只管「先把火撒在玩家身上」。
		if (!WolfDiscCarry.isOwnedBy(mob, player)) {
			mob.setTarget(player);
			mob.setLastHurtByMob(player);
		}
		return true;
	}

	/**
	 * <b>看门狗：叼着盘的狼不许用原版移动 AI</b>（玩家要求「像骷髅一样远程拉扯」）。
	 *
	 * <p>为什么放在 tick 里而不是 Goal 的 {@code start()}：
	 * 26.1.2 的 {@code GoalSelector} 内部是 {@code ObjectLinkedOpenHashSet}，
	 * goal <b>按插入顺序</b>评估（不是按 priority）。原版 goal 先插入，所以只要狼有目标，
	 * {@code LeapAtTargetGoal}（JUMP+MOVE，扑咬）/ {@code MeleeAttackGoal}（MOVE）就先启动并占住 MOVE，
	 * 我们后加的 goal 根本进不去。这里直接在实体 tick 之前
	 * {@code disableControlFlag(MOVE)}，把原版所有吃 MOVE 的 goal 一次关掉，
	 * 只留我们自己的 {@code navigation} 走位。
	 *
	 * <p>只禁 MOVE、不禁 JUMP —— {@code FloatGoal} 占 JUMP，禁了狼掉水里会溺水。
	 */
	@SubscribeEvent
	public static void onWolfTick(EntityTickEvent.Pre event) {
		if (!(event.getEntity() instanceof Wolf wolf) || wolf.level().isClientSide()) {
			return;
		}
		// ★ 玩家要求：嘴里叼着药水飞盘的狗，每刻读取条目获得所有效果（各 20 刻；
		//   瞬间效果按配置的冷却触发），且不消耗残留量。放在「坐下」早退之前 ——
		//   坐下的狗仍然叼着盘，照样吃得到。
		WolfDiscPotion.tick(wolf);
		// ★ 坐下的狼必须完全交给原版 SitWhenOrderedToGoal：
		//   不仅归还 MOVE，还要清掉走位 Goal 留下的导航路径 ——
		//   否则它会保持坐姿继续朝目标方向滑走（玩家实测到这个 bug）。
		if (wolf.isOrderedToSit()) {
			if (MOVE_LOCKED.remove(wolf) != null) {
				wolf.goalSelector.enableControlFlag(Goal.Flag.MOVE);
			}
			wolf.getNavigation().stop();
			return;
		}
		// ★ 队友协同（玩家要求「一只狗拉扯时其它狗跟上去帮忙」）：
		//   没叼盘的狼走原版近战 —— 这里把「队友正在用飞盘打的目标」写进它的 target，
		//   原版 MeleeAttackGoal 就会带它扑上去撕咬。（叼盘的狼由 WolfThrowDiscGoal 接管远程，
		//   不在这里设 target，避免和它的远程拉扯打架。）
		maybeJoinAllyTarget(wolf);

		// ★ 玩家要求「其他狗和它一起跑，不要留在主人身边等传送」：
		//   附近有队友正在冲锋（追盘 / 拉扯）时，这条狼也占住 MOVE（挡掉 FollowOwnerGoal），
		//   用 navigation 跟着那队友一起跑过去 —— 而不是被原版跟随 AI 拴在主人脚边。
		boolean followingPack = followPackLeader(wolf);
		if (shouldTakeOverMove(wolf) || followingPack) {
			MOVE_LOCKED.put(wolf, Boolean.TRUE);
			wolf.goalSelector.disableControlFlag(Goal.Flag.MOVE);
		} else if (MOVE_LOCKED.remove(wolf) != null) {
			// 只在「之前确实被我们禁过」时才归还，避免干扰别的模组禁用的标志。
			wolf.goalSelector.enableControlFlag(Goal.Flag.MOVE);
		}
	}

	/**
	 * <b>跟着冲锋的队友一起跑</b>（玩家要求「其他狗和它一起跑，不要留在主人身边等传送」）。
	 *
	 * <p>原版 {@code FollowOwnerGoal} 会把闲置的狼拴在主人脚边，距离太远就直接传送 ——
	 * 所以一只狗冲出去追盘 / 拉扯时，其它狗只是站在原地等，看起来像"不帮忙"。
	 * 这里让闲置的狼改跟<b>冲锋中的队友</b>：占住 MOVE 挡掉 FollowOwnerGoal，
	 * 每刻把导航指向队友，真正一起跑过去。队友停手 / 走远 / 坐下了就解除，交还 MOVE。
	 *
	 * @return 这条狼此刻是否正在跟随某个冲锋队友
	 */
	private static boolean followPackLeader(Wolf wolf) {
		if (!(wolf.level() instanceof ServerLevel level)) {
			return false;
		}
		if (!wolf.isTame() || wolf.isOrderedToSit() || wolf.isBaby()) {
			releasePackLeader(wolf);
			return false;
		}
		if (wolf.getHealth() < wolf.getMaxHealth() * 0.25F) {
			releasePackLeader(wolf); // 濒死让原版逃命
			return false;
		}
		// 自己已经在跑飞盘 Goal（追盘 / 拉扯）—— 它有自己的导航，别用跟随覆盖掉。
		if (isDiscGoalRunning(wolf, WolfFetchDiscGoal.class)
				|| isDiscGoalRunning(wolf, WolfThrowDiscGoal.class)) {
			releasePackLeader(wolf);
			return false;
		}
		// 注意：这里刻意<b>不</b>因为「自己有目标」就退出 —— 玩家要的是「前狼假寐盖以诱敌」：
		// 正面那只（leader）牵制，其余从背后包抄。目标由 maybeJoinAllyTarget 派好，
		// 但走位仍由这里的包抄导航接管（禁 MOVE 挡掉原版正面扑咬）。

		// 先复用上次的 leader（如果它还valid），否则重新找一个最近的。
		Wolf leader = PACK_LEADER.get(wolf);
		if (leader == null || !isCharging(leader) || leader.distanceToSqr(wolf) > PACK_RADIUS * PACK_RADIUS) {
			leader = findChargingAlly(wolf, level);
			if (leader == null) {
				releasePackLeader(wolf);
				wolf.getNavigation().stop();
				return false;
			}
			PACK_LEADER.put(wolf, leader);
		}

		// ★「前狼假寐盖以诱敌」：不挤到 leader 正面，而是绕到它牵制的敌人<b>背后</b>埋伏。
		//   背后 = 敌人位置 +（敌人 - leader）方向 × FLANK_DISTANCE，即 leader 的正对面。
		//   这样 leader 在正面吸引仇恨，我们这几只从后方扑上去。
		LivingEntity enemy = WolfThrowDiscGoal.currentTarget(leader);
		if (enemy == null || !enemy.isAlive() || enemy.isRemoved()) {
			enemy = leader.getTarget();
		}
		if (enemy != null && enemy.isAlive() && !enemy.isRemoved()) {
			// 已经绕到敌人跟前 ⇒ 归还 MOVE，让原版 MeleeAttackGoal 从背后扑上去撕咬
			// （一直禁着 MOVE 的话它只会站在埋伏点不动）。
			if (wolf.distanceToSqr(enemy) <= FLANK_DISTANCE * FLANK_DISTANCE) {
				releasePackLeader(wolf);
				return false;
			}
			Vec3 behind = enemy.position()
					.add(enemy.position().subtract(leader.position()).normalize().scale(FLANK_DISTANCE));
			wolf.getNavigation().moveTo(behind.x, behind.y, behind.z, PACK_SPEED);
		} else {
			// leader 没锁定敌人（例如正在追一枚落地的飞盘）：先跟到它身边。
			wolf.getNavigation().moveTo(leader, PACK_SPEED);
		}
		return true;
	}

	/** 释放这条狼的跟随关系（不在这里归还 MOVE，统一由 tick 尾部的 MOVE_LOCKED 处理）。 */
	private static void releasePackLeader(Wolf wolf) {
		Wolf old = PACK_LEADER.remove(wolf);
		if (old != null) {
			wolf.getNavigation().stop();
		}
	}

	/** 这条狼是不是正在「冲锋」（追盘 / 掷盘拉扯 / 正追着目标打）—— 别的狼该跟它跑。 */
	private static boolean isCharging(Wolf wolf) {
		if (!wolf.isAlive() || wolf.isRemoved() || wolf.isOrderedToSit() || !wolf.isTame()) {
			return false;
		}
		return isDiscGoalRunning(wolf, WolfFetchDiscGoal.class)
				|| isDiscGoalRunning(wolf, WolfThrowDiscGoal.class)
				|| (wolf.getTarget() != null && wolf.getTarget().isAlive());
	}

	/** 找附近最近的一只「正在冲锋」、且主人相同的狼；不把自己算进去。 */
	private static @Nullable Wolf findChargingAlly(Wolf self, ServerLevel level) {
		LivingEntity owner = self.getOwner();
		List<Wolf> allies = level.getEntitiesOfClass(Wolf.class,
				self.getBoundingBox().inflate(PACK_RADIUS),
				other -> other != self && isCharging(other)
						&& (owner == null || owner == other.getOwner()));
		Wolf best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Wolf candidate : allies) {
			double distance = self.distanceToSqr(candidate);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = candidate;
			}
		}
		return best;
	}

	/**
	 * <b>没叼盘的狼跟队友一起上</b>（玩家要求「一只狗拉扯时其它狗跟上去砸飞盘 / 近战撕咬」）。
	 *
	 * <p>叼盘的狼走 {@link WolfThrowDiscGoal} 的远程路线，没叼盘的走原版近战 —— 只需把
	 * 「附近队友正在用飞盘打的目标」写进它的 {@code target}，原版 {@code MeleeAttackGoal}
	 * 自然带它扑上去。目标来源是共享表（已经被叼盘狗按三类规则筛过），所以不会自己找怪。
	 *
	 * <p>节流：每 10 刻才查一次共享表，且只在它没有自己目标时才接手，避免覆盖原版仇恨。
	 */
	private static void maybeJoinAllyTarget(Wolf wolf) {
		if (!(wolf.level() instanceof ServerLevel level)) {
			return;
		}
		if (!wolf.isTame() || wolf.isOrderedToSit()) {
			return;
		}
		// 濒死时让原版逃命，不拉它去帮忙。
		if (wolf.getHealth() < wolf.getMaxHealth() * 0.25F) {
			return;
		}
		// 叼着盘 / 正在叼盘：交给远程 AI，别在这里改成近战目标。
		if (WolfDiscCarry.hasDisc(wolf) || isDiscGoalRunning(wolf, WolfFetchDiscGoal.class)) {
			return;
		}
		// 已经有自己的目标（玩家点名 / 真的恨它）：尊重原版仇恨，不覆盖。
		LivingEntity existing = wolf.getTarget();
		if (existing != null && existing.isAlive() && !existing.isRemoved()) {
			return;
		}
		long gameTime = level.getGameTime();
		Long last = ALLY_TARGET_CHECK.get(wolf);
		if (last != null && gameTime - last < 10L) {
			return;
		}
		ALLY_TARGET_CHECK.put(wolf, gameTime);

		LivingEntity allyTarget = WolfDiscTargetShare.findNearbyTarget(wolf, 16.0D, gameTime);
		if (allyTarget == null || !isValidAllyTarget(wolf, allyTarget)) {
			return;
		}
		wolf.setTarget(allyTarget);
	}

	/** 队友目标能不能被这条没叼盘的狼近战追：和叼盘狗同口径的友军 / 规则排除。 */
	private static boolean isValidAllyTarget(Wolf wolf, LivingEntity target) {
		LivingEntity owner = wolf.getOwner();
		if (target == owner || target.isRemoved() || !target.isAlive() || target.isSpectator()) {
			return false;
		}
		if (target instanceof OwnableEntity ownable && ownable.getOwner() == owner) {
			return false;
		}
		if (owner != null && target.isAlliedTo(owner)) {
			return false;
		}
		if (owner instanceof ServerPlayer player && DiscManualTarget.isSuppressed(player, target)) {
			WolfDiscTargetShare.clear(target);
			return false;
		}
		if (DiscOrbit.isUnderwaterTarget(target)) {
			return false;
		}
		return !(wolf.level() instanceof ServerLevel level && ProjectileImmunity.isImmune(level, target));
	}

	/** 这条狼现在该不该由「叼盘 AI」接管移动权。 */
	private static boolean shouldTakeOverMove(Wolf wolf) {
		if (!wolf.isTame() || wolf.isOrderedToSit()) {
			return false;
		}
		// 濒死时让原版逃命 Goal 接管。
		if (wolf.getHealth() < wolf.getMaxHealth() * 0.25F) {
			return false;
		}
		// 正在跑「去叼飞盘」或「扔飞盘 / 拉扯」的 Goal —— 两者都要接管移动权。
		// 尤其扔出去后主手会空一段时间，光看 hasDisc 会提前放手让狼冲上去。
		if (isDiscGoalRunning(wolf, WolfFetchDiscGoal.class)
				|| isDiscGoalRunning(wolf, WolfThrowDiscGoal.class)) {
			return true;
		}
		if (!WolfDiscCarry.hasDisc(wolf)) {
			return false;
		}
		LivingEntity target = wolf.getTarget();
		return target != null && target.isAlive() && wolf.distanceToSqr(target) <= 256.0D;
	}

	/** 这条狼此刻是不是正在跑指定的那条飞盘 Goal。 */
	private static boolean isDiscGoalRunning(Wolf wolf, Class<?> type) {
		for (WrappedGoal wrapped : wolf.goalSelector.getAvailableGoals()) {
			if (wrapped.isRunning() && type.isInstance(wrapped.getGoal())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * <b>叼着盘的时候不许用爪子咬</b>（玩家要求）。
	 *
	 * <p>只对<b>狼</b>生效：{@code MobDiscEquipment} 会给僵尸 / 骷髅一类敌对生物发飞盘，
	 * 以前这里只判断「主手是不是飞盘」，结果那群怪的近战伤害被一起取消，
	 * 变成「拿着盘就完全不会打人」—— 玩家明确指出这是错的。现在限定 {@link Wolf}。
	 *
	 * <p>判定方式：伤害的 {@code directEntity} 必须是狼<b>自己</b>。
	 * 飞盘 / 环绕盘造成的伤害里 {@code directEntity} 是盘实体（{@code getEntity()} 才是主人），
	 * 所以不会误伤它自己的投掷攻击。
	 */
	@SubscribeEvent
	public static void onIncomingDamage(LivingIncomingDamageEvent event) {
		DamageSource source = event.getSource();
		if (!(source.getEntity() instanceof Wolf wolf) || source.getDirectEntity() != wolf) {
			return;
		}
		if (wolf.getMainHandItem().getItem() instanceof ThrowingDiscItem) {
			event.setCanceled(true);
		}
	}

	/**
	 * 死亡时把<b>狼嘴里</b>的盘吐出来（先清掉环绕组件，不然掉在地上的那份永远是「跟随中」）。
	 *
	 * <p>★ 这里必须严格限定 {@link Wolf}。曾经写成 {@code instanceof Mob}，
	 * 结果<b>所有拿飞盘的怪物</b>（骷髅 / 猪灵飞盘变种）死亡时也会被这条逻辑
	 * 直接 {@code spawnAtLocation} 一枚满耐久的盘 —— 100% 掉落、且毫无磨损，
	 * 正是玩家反复反馈的「一杀就掉一枚完整飞盘」。怪物那边统一由
	 * {@code MobDiscJoinEvents#onDeath / #onDrops} 按原版口径结算。
	 */
	@SubscribeEvent
	public static void onDeath(LivingDeathEvent event) {
		if (!(event.getEntity() instanceof Wolf wolf)) {
			return;
		}
		ItemStack mouth = wolf.getMainHandItem();
		if (!(mouth.getItem() instanceof ThrowingDiscItem)) {
			return;
		}
		if (!(wolf.level() instanceof ServerLevel level)) {
			return;
		}
		// 狼死了 ⇒ 撤掉它登记的所有共享目标，别的狗不会继续追它留下的目标。
		WolfDiscTargetShare.clear(wolf);
		wolf.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
		ItemStack drop = mouth.copy();
		drop.remove(full_funny.init.FullFunnyModDataComponents.ORBIT_DEPLOYED.get());
		// 正在环绕的那一枚也跟着尸体一起收掉（否则它会因为主人死亡而自行 discard，
		// 但这里先把 id 清了，避免地面那份物品仍显示「跟随中」）。
		wolf.spawnAtLocation(level, drop);
	}
}
