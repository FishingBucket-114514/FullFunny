package full_funny.entity;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.ActivityData;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.StopAttackingIfTargetInvalid;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.piglin.PiglinAi;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.monster.piglin.PiglinBruteAi;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.phys.Vec3;

/**
 * <b>猪灵的掷盘 AI</b>（玩家要求：像使用弩一样使用飞盘）。
 *
 * <h2>为什么不能只加一条 Goal</h2>
 * <p>26.1.2 的猪灵是 <b>Brain AI</b>，不是靠 {@code goalSelector} 走位的普通怪：
 * 它的战斗行为写在 {@link PiglinAi#getActivities} 的 {@code FIGHT} 活动里
 * （原版是 {@code MeleeAttack} / {@code SpearAttack} / {@code CrossbowAttack}）。
 * 只往 {@code goalSelector} 塞一条投掷 goal，会被 Brain 每 tick 设置的移动目标盖掉，
 * 而且 Brain 里的近战行为仍在，猪灵会冲上来用飞盘敲人。
 *
 * <p>所以这里把猪灵 Brain 的 {@code FIGHT} 活动整体换成一个
 * {@link DiscAttackBehavior}：保持弩的 8 格射程、站定投掷、被贴脸后退，
 * 出手间隔按 {@link MobDiscThrower#cooldownTicks}（猪灵是骷髅的 1 / 1.5 / 2 倍，
 * 蛮兵再 ×2）。
 *
 * <p>只在「掷盘射手」身上替换；被盾牌拍飞 / 耐久耗尽彻底缴械后，
 * {@link #restore(Mob)} 会把原版活动重建回来，让它恢复普通近战。
 */
public final class PiglinDiscBrain {

	/** 已经替换过的 Brain 实例（Brain 会在区块重载 / 维度切换时重建）。 */
	private static final Map<Brain<?>, Boolean> PATCHED =
			Collections.synchronizedMap(new WeakHashMap<>());

	/**
	 * 闪避请求：挨打时由 {@code ArcherCombatEvents} 写入，{@link DiscAttackBehavior} 下一 tick 取走。
	 *
	 * <p>为什么用一张表而不是直接拿 behavior 实例：Brain 的行为是在 {@code rebuild} 时
	 * 重新构造的，外部拿不到那个实例；用 UUID 传一次短命请求最简单，
	 * 5 刻内没人取就作废（不会积压）。
	 */
	private static final Map<java.util.UUID, Dodge> DODGE = new java.util.concurrent.ConcurrentHashMap<>();

	/** 一次闪避请求：方向、谁打的、过期刻。 */
	private record Dodge(int side, LivingEntity from, int expireTick) {
	}

	private PiglinDiscBrain() {
	}

	/** 让猪灵做一次横向闪避（由 {@link MobDiscEquipment#requestDodge} 分流进来）。 */
	public static void requestDodge(Mob mob, int side, LivingEntity attacker) {
		DODGE.put(mob.getUUID(), new Dodge(side >= 0 ? 1 : -1, attacker, mob.tickCount + 5));
	}

	/** 取走并清空这只猪灵的闪避请求；过期（超过 5 刻）视为没有。 */
	private static Dodge pollDodge(Mob mob) {
		Dodge dodge = DODGE.remove(mob.getUUID());
		if (dodge == null || dodge.expireTick() < mob.tickCount) {
			return null;
		}
		return dodge;
	}

	/** 把猪灵 / 猪灵蛮兵的 FIGHT 活动换成掷盘行为；重复调用是安全的。 */
	public static void install(Mob mob) {
		if (mob instanceof Piglin piglin) {
			Brain<Piglin> brain = piglin.getBrain();
			if (PATCHED.put(brain, Boolean.TRUE) == null) {
				patch(brain, PiglinAi.getActivities(piglin));
			}
		} else if (mob instanceof PiglinBrute brute) {
			Brain<PiglinBrute> brain = brute.getBrain();
			if (PATCHED.put(brain, Boolean.TRUE) == null) {
				patch(brain, PiglinBruteAi.getActivities(brute));
			}
		}
	}

	/** 缴械后恢复原版 Brain 活动（近战 / 长矛 / 弩）。 */
	public static void restore(Mob mob) {
		if (mob instanceof Piglin piglin) {
			Brain<Piglin> brain = piglin.getBrain();
			PATCHED.remove(brain);
			rebuild(brain, PiglinAi.getActivities(piglin), false);
		} else if (mob instanceof PiglinBrute brute) {
			Brain<PiglinBrute> brain = brute.getBrain();
			PATCHED.remove(brain);
			rebuild(brain, PiglinBruteAi.getActivities(brute), false);
		}
	}

	private static <E extends Mob> void patch(Brain<E> brain, List<ActivityData<E>> activities) {
		rebuild(brain, activities, true);
	}

	/**
	 * 重建整张活动表。
	 *
	 * <p>{@code Brain#removeAllBehaviors} 只清行为、不清记忆，所以猪灵的仇恨 / 游荡记忆
	 * 都会保留；随后把原版活动逐个加回去，{@code FIGHT} 换成掷盘行为。
	 */
	private static <E extends Mob> void rebuild(Brain<E> brain, List<ActivityData<E>> activities,
			boolean replaceFight) {
		brain.removeAllBehaviors();
		for (ActivityData<E> data : activities) {
			if (replaceFight && data.activityType() == Activity.FIGHT) {
				ImmutableList.Builder<Pair<Integer, BehaviorControl<? super E>>> builder = ImmutableList.builder();
				BehaviorControl<? super E> disc = new DiscAttackBehavior<E>();
				BehaviorControl<? super E> stopWhenInvalid = StopAttackingIfTargetInvalid.create();
				builder.add(Pair.of(10, disc));
				builder.add(Pair.of(10, stopWhenInvalid));
				brain.addActivity(Activity.FIGHT, builder.build(),
						data.conditions(), data.memoriesToEraseWhenStopped());
			} else {
				brain.addActivity(data.activityType(), data.behaviorPriorityPairs(),
						data.conditions(), data.memoriesToEraseWhenStopped());
			}
		}
	}

	/**
	 * 掷盘战斗行为：站定在弩的射程上，蓄力 8 刻后把飞盘扔出去。
	 *
	 * <p>移动规则对齐原版 {@code CrossbowAttack}：超出射程 / 看不见目标就靠近，
	 * 进入射程后停住；被贴到 5 格以内则后退拉开距离。
	 */
	private static final class DiscAttackBehavior<E extends Mob> extends Behavior<E> {

		/** 太近就后退（格）：只有真正贴脸才退。 */
		private static final double RETREAT_RANGE = 2.5D;

		/** 后退目标距离（格）：退到 5 格够用，不跑到射程边缘（那样会「一直往后跑」）。 */
		private static final double RETREAT_TARGET = 5.0D;

		/** 太近不出手（格）。 */
		private static final double MIN_RANGE = 2.5D;

		/** 闪避持续刻数 / 冷却 / 横移距离 / 横移速度（与骷髅的射手 AI 同一套手感）。 */
		private static final int DODGE_TICKS = 10;
		private static final int DODGE_COOLDOWN = 30;
		private static final double DODGE_DISTANCE = 3.5D;
		private static final double DODGE_SPEED = 1.35D;

		private int cooldown;
		private int windup;
		private int seeTime;
		private int pathDelay;

		/** 闪避状态。 */
		private int dodgeTicks;
		private int dodgeCooldown;
		private int dodgeSide = 1;
		private LivingEntity dodgeFrom;

		DiscAttackBehavior() {
			super(Map.of(MemoryModuleType.ATTACK_TARGET, MemoryStatus.VALUE_PRESENT), 1200);
		}

		@Override
		protected boolean checkExtraStartConditions(ServerLevel level, E mob) {
			// ★ 待取件期间停止攻击 Brain：取件是纯被动的（老盘优先 / 统一接触半径 4.5 格），
			//   不寻路也不追盘，所以这里只让出攻击、不争导航。
			if (MobDiscEquipment.isSeeking(mob)) {
				return false;
			}
			LivingEntity target = targetOf(mob);
			return target != null && target.isAlive() && MobDiscEquipment.isArcher(mob);
		}

		@Override
		protected boolean canStillUse(ServerLevel level, E mob, long gameTime) {
			return checkExtraStartConditions(level, mob);
		}

		@Override
		protected void start(ServerLevel level, E mob, long gameTime) {
			this.cooldown = 0;
			this.windup = 0;
			this.seeTime = 0;
			this.pathDelay = 0;
			this.dodgeTicks = 0;
			// ★ 清掉残留的「走过去」记忆：否则 Brain 的 MoveToTargetSink 会在
			//   我们设好导航之后再走一遍旧目标，把站位（贴脸后退 / 站定）覆盖掉。
			mob.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
			mob.setAggressive(true);
		}

		@Override
		protected void stop(ServerLevel level, E mob, long gameTime) {
			mob.setAggressive(false);
			mob.getNavigation().stop();
			this.windup = 0;
			this.seeTime = 0;
			this.dodgeTicks = 0;
		}

		@Override
		protected void tick(ServerLevel level, E mob, long gameTime) {
			LivingEntity target = targetOf(mob);
			if (target == null) {
				return;
			}
			mob.getLookControl().setLookAt(target, 30.0F, 30.0F);

			boolean hasLineOfSight = mob.getSensing().hasLineOfSight(target);
			this.seeTime = hasLineOfSight ? this.seeTime + 1 : this.seeTime - 1;
			double distanceSqr = mob.distanceToSqr(target);
			float radius = MobDiscThrower.attackRadius(mob);
			double radiusSqr = radius * radius;

			// ===== 闪避：刚挨打的那几刻先横向滑开（优先级最高）=====
			if (this.dodgeCooldown > 0) {
				this.dodgeCooldown--;
			}
			Dodge request = PiglinDiscBrain.pollDodge(mob);
			if (request != null && this.dodgeCooldown <= 0 && this.dodgeTicks <= 0) {
				this.dodgeSide = request.side();
				this.dodgeFrom = request.from();
				this.dodgeTicks = DODGE_TICKS;
				this.dodgeCooldown = DODGE_COOLDOWN;
			}

			// ===== 走位：弩的射程内站定，太远靠近，贴脸后退 =====
			if (this.dodgeTicks > 0) {
				this.dodgeTicks--;
				this.stepDodge(mob, target);
				this.pathDelay = 0;
			} else if (distanceSqr > radiusSqr || this.seeTime < 5) {
				if (--this.pathDelay <= 0) {
					this.pathDelay = 10 + mob.getRandom().nextInt(10);
					mob.getNavigation().moveTo(target, 1.0D);
				}
			} else {
				this.pathDelay = 0;
				mob.getNavigation().stop();
				// 被贴到脸上：像原版 BackUpIfTooClose 一样退到弩的射程上。
				if (distanceSqr < RETREAT_RANGE * RETREAT_RANGE && mob.tickCount % 10 == 0) {
					retreat(mob, target);
				}
			}

			// ===== 出手：蓄力 → 扔飞盘 → 冷却 =====
			if (this.cooldown > 0) {
				this.cooldown--;
			}
			if (this.windup > 0) {
				if (--this.windup == 0) {
					this.cooldown = MobDiscThrower.throwAt(mob, target)
							? MobDiscThrower.cooldownTicks(mob) : 5;
				}
				return;
			}
			if (this.cooldown <= 0 && hasLineOfSight
					&& distanceSqr <= radiusSqr
					&& distanceSqr >= MIN_RANGE * MIN_RANGE
					&& MobDiscThrower.canThrow(mob)) {
				// ★ 末影飞盘走连发档（1 刻蓄力），其余飞盘照旧 8 刻。
				this.windup = MobDiscThrower.windupTicks(mob);
			}
		}

		/** 闪避这一步：朝「垂直于攻击者视线」的方向横移一小段（与骷髅射手同一口径）。 */
		private void stepDodge(Mob mob, LivingEntity target) {
			LivingEntity from = this.dodgeFrom != null ? this.dodgeFrom : target;
			if (from == null) {
				return;
			}
			double dx = mob.getX() - from.getX();
			double dz = mob.getZ() - from.getZ();
			double length = Math.sqrt(dx * dx + dz * dz);
			if (length < 1.0E-4D) {
				return;
			}
			double sideX = -dz / length * this.dodgeSide;
			double sideZ = dx / length * this.dodgeSide;
			mob.getNavigation().moveTo(mob.getX() + sideX * DODGE_DISTANCE, mob.getY(),
					mob.getZ() + sideZ * DODGE_DISTANCE, DODGE_SPEED);
		}

		private static void retreat(Mob mob, LivingEntity target) {
			Vec3 away = mob.position().subtract(target.position());
			Vec3 horizontal = new Vec3(away.x, 0.0D, away.z);
			if (horizontal.lengthSqr() < 1.0E-6D) {
				return;
			}
			Vec3 dir = horizontal.normalize();
			double x = target.getX() + dir.x * RETREAT_TARGET;
			double z = target.getZ() + dir.z * RETREAT_TARGET;
			mob.getNavigation().moveTo(x, mob.getY(), z, 1.0D);
		}

		private static LivingEntity targetOf(Mob mob) {
			return mob.getBrain().getMemory(MemoryModuleType.ATTACK_TARGET).orElse(null);
		}
	}
}
