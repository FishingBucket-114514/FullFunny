package full_funny.entity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.monster.piglin.PiglinBrute;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import full_funny.init.FullFunnyModEntities;
import full_funny.init.FullFunnyModSounds;
import full_funny.item.ThrowingDiscItem;
import full_funny.util.EnderDiscTraits;
import full_funny.util.SculkDiscTraits;

/**
 * <b>生物掷盘的共用口径</b>：出手动作、能不能扔、以及不同类型生物之间的出手节奏。
 *
 * <p>玩家要求「只让持弓的骷髅和持弩的猪灵有飞盘变种，并像使用弓 / 弩一样使用飞盘」：
 * <ul>
 *   <li><b>骷髅</b>走和原版 {@code RangedBowAttackGoal} 一样的节奏（见
 *       {@link ThrowingDiscMobGoal}）：射程 16 格、蓄力 8 刻、冷却 10~30 刻；</li>
 *   <li><b>猪灵</b>走和原版 {@code CrossbowAttack} 一样的节奏：射程 8 格；
 *       攻击频次是骷髅的 <b>1 / 1.5 / 2 倍</b>（简单 / 普通 / 困难），
 *       所以这里把「骷髅一次完整出手周期」按倍率缩短；</li>
 *   <li><b>猪灵蛮兵</b>（如果它真的拿着弩）是猪灵的 <b>2 倍</b>。</li>
 * </ul>
 *
 * <p>注意：原版猪灵蛮兵的默认武器是金斧，<b>不会自然持弩</b>，所以正常游戏里
 * 不会出现猪灵蛮兵的飞盘变种；这里的 2 倍规则只在数据包 / 指令给它塞了弩时生效。
 */
public final class MobDiscThrower {

	/** 骷髅（弓）射程（格）：与原版 {@code RangedBowAttackGoal(this, 1.0, 20, 15.0F)} 一致。 */
	public static final float BOW_ATTACK_RADIUS = 15.0F;

	/** 猪灵（弩）射程（格），与原版 {@code CrossbowAttack} 一致。 */
	public static final float CROSSBOW_ATTACK_RADIUS = 8.0F;

	/** 出手前的蓄力刻数（举臂动作）。 */
	public static final int WINDUP_TICKS = 8;

	/** 冷却基数与随机上限：骷髅一次出手后的间隔是 10~30 刻。 */
	private static final int COOLDOWN_BASE = 10;
	private static final int COOLDOWN_RANDOM = 20;

	private MobDiscThrower() {
	}

	/**
	 * 射程缓存键（写在生物 persistent data 上）：飞盘掷出后主手为空，
	 * 但射手的「主动射击范围」仍要按它那枚飞盘的飞行范围算，所以用缓存兜底。
	 */
	private static final String REACH_TAG = "full_funny_disc_reach";

	/**
	 * ★ 末影飞盘连发档：本次出手用的是不是末影飞盘。
	 *
	 * <p>写在生物 persistent data 上 —— 这是必需的：冷却在 {@code throwAt} <b>之后</b>才计算，
	 * 那时主手已经被 {@code shrink} 空了，再读主手物品判断不出刚扔的是末影盘。
	 */
	private static final String LAST_THROW_ENDER_TAG = "full_funny_last_throw_ender";

	/**
	 * 这只射手的主动射击范围（格）—— ★ 玩家要求：<b>取决于手里飞盘的飞行范围</b>。
	 *
	 * <p>不再用固定的「弓 15 / 弩 8」：铜 24 / 铁 32 / 钻石 40 / 下界合金 48 / 金 64，
	 * 越远的盘打得越远。飞盘掷出去、主手暂时为空时读 {@link #rememberReach} 存的缓存；
	 * 都没有才退回旧的弓 / 弩固定值（理论上不会走到）。
	 */
	public static float attackRadius(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		if (held.getItem() instanceof ThrowingDiscItem) {
			return (float) full_funny.util.DiscReach.of(held);
		}
		float cached = mob.getPersistentData().getFloatOr(REACH_TAG, -1.0F);
		if (cached > 0.0F) {
			return cached;
		}
		return mob instanceof AbstractPiglin ? CROSSBOW_ATTACK_RADIUS : BOW_ATTACK_RADIUS;
	}

	/** 记下这只射手飞盘的飞行范围，供飞盘脱手飞行期间继续用同一射程。 */
	public static void rememberReach(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		if (held.getItem() instanceof ThrowingDiscItem) {
			mob.getPersistentData().putFloat(REACH_TAG, (float) full_funny.util.DiscReach.of(held));
		}
	}

	/**
	 * 出手后的冷却（刻）。
	 *
	 * <p>骷髅：10~30 刻。
	 * <p>猪灵：按难度把「骷髅的完整出手周期（蓄力 8 + 冷却）」除以 1 / 1.5 / 2；
	 * 猪灵蛮兵再除以 2。这样简单难度与骷髅同频，普通 / 困难依次更快。
	 */
	/**
	 * 出手前的蓄力刻数 —— ★ 末影飞盘走连发档：1 刻（AI 的出手发生在「蓄力从 1 减到 0」
	 * 那一刻，所以最小只能是 1，设 0 反而永远不出手）；其余飞盘照旧 {@value #WINDUP_TICKS} 刻举臂。
	 */
	public static int windupTicks(Mob mob) {
		return EnderDiscTraits.isEnderDisc(mob.getMainHandItem()) ? 1 : WINDUP_TICKS;
	}

	public static int cooldownTicks(Mob mob) {
		// ★ 玩家要求：生物用末影飞盘时「和玩家一直按右键一样」连发。
		//   玩家侧右键没有独立冷却，末影盘又是瞬移回手，所以能几乎每刻一枚。
		//   这里把末影盘的冷却压到 1 刻（不设 0 是为了避免同一 tick 内蓄力/出手重入）。
		if (mob.getPersistentData().getBoolean(LAST_THROW_ENDER_TAG).orElse(false)) {
			return 1;
		}
		int base = COOLDOWN_BASE + mob.getRandom().nextInt(COOLDOWN_RANDOM);
		if (!(mob instanceof AbstractPiglin)) {
			return base;
		}
		double multiplier = frequencyMultiplier(mob);
		int skeletonCycle = WINDUP_TICKS + base;
		int cooldown = (int) Math.round(skeletonCycle / multiplier) - WINDUP_TICKS;
		return Math.max(1, cooldown);
	}

	/** 猪灵的出手频次倍率：简单 1、普通 1.5、困难 2；蛮兵再 ×2。 */
	private static double frequencyMultiplier(Mob mob) {
		double multiplier = switch (mob.level().getDifficulty()) {
			case EASY -> 1.0D;
			case NORMAL -> 1.5D;
			case HARD -> 2.0D;
			default -> 1.0D;
		};
		if (mob instanceof PiglinBrute) {
			multiplier *= 2.0D;
		}
		return multiplier;
	}

	/**
	 * 手里这一件能不能「当普通飞盘扔出去」。
	 *
	 * <p>带<b>忠诚</b>的飞盘是跟随武器，交给 {@code MobLoyaltyAutoOrbit} 部署成环绕体，
	 * 不从这里投掷。
	 */
	public static boolean canThrow(Mob mob) {
		ItemStack held = mob.getMainHandItem();
		if (!(held.getItem() instanceof ThrowingDiscItem)) {
			return false;
		}
		return full_funny.util.DiscOrbit.loyalty(held, mob.level().registryAccess()) <= 0;
	}

	/**
	 * 掷出飞盘：从主手拿走一份副本交给实体（扣 1 点耐久，耐久归零就碎掉），
	 * 然后按目标位置算出俯仰 / 偏航角扔出去 —— 与玩家右击时使用的
	 * {@code shootFromRotation} 完全同一条路径。
	 *
	 * @return {@code true} = 真的扔出去了；{@code false} = 手里已经没有可扔的飞盘
	 */
	public static boolean throwAt(Mob mob, LivingEntity target) {
		if (!(mob.level() instanceof ServerLevel serverLevel) || target == null) {
			return false;
		}
		ItemStack held = mob.getMainHandItem();
		if (!(held.getItem() instanceof ThrowingDiscItem)) {
			return false;
		}
		// ★ 末影飞盘连发档：出手前记下这一枚是不是末影盘，供下面算冷却时读
		//   （throwAt 之后主手就空了，那时已无法从物品本身判断）。
		mob.getPersistentData().putBoolean(LAST_THROW_ENDER_TAG,
				EnderDiscTraits.isEnderDisc(held));

		// ★ 玩家要求：飞盘变种怪物也能触发幽匿飞盘的「特殊攻击」——累计条满时
		//   下一次出手不扔盘，直接朝目标发一道监守者式音波，并把累计清零。
		if (SculkDiscTraits.isSculkDisc(held) && SculkDiscTraits.isFull(held)) {
			SculkSonicWave.fire(serverLevel, mob, held, target);
			SculkDiscTraits.setAttacks(held, 0);
			mob.swing(InteractionHand.MAIN_HAND);
			return true;
		}

		// 出手前记下这枚飞盘的飞行范围：脱手飞行期间主手为空，射手仍按同一射程走位。
		rememberReach(mob);
		ItemStack thrown = held.copyWithCount(1);
		// ★ 玩家要求：飞盘变种生物用飞盘「和创造模式一样不产生损耗」。
		//   出手这 1 点耐久是损耗链路的第一环 —— 连发下每 2 刻就扣 1，末影盘很快碎在手里，
		//   canThrow 变 false 后 AI 就空转卡死（这就是之前「生物 AI 严重问题」的根因）。
		//   变种生物直接跳过，和飞行磨损 / 药水残留 / 环绕磨损（都走 CreativeOwner）口径一致。
		if (thrown.isDamageableItem() && !full_funny.util.CreativeOwner.hasInfiniteMaterials(mob)) {
			int nextDamage = thrown.getDamageValue() + 1;
			if (nextDamage >= thrown.getMaxDamage()) {
				// 耐久耗尽：这一枚碎在手里，不生成实体
				mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
				serverLevel.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
						SoundEvents.ITEM_BREAK.value(), SoundSource.HOSTILE, 0.7F, 1.0F);
				return false;
			}
			thrown.setDamageValue(nextDamage);
		}
		held.shrink(1);
		mob.setItemSlot(EquipmentSlot.MAINHAND, held.isEmpty() ? ItemStack.EMPTY : held);

		Vec3 from = mob.getEyePosition();
		Vec3 aim = target.getBoundingBox().getCenter();
		Vec3 direction = aim.subtract(from);
		double horizontal = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
		float yaw = (float) (Mth.atan2(direction.z, direction.x) * (180.0D / Math.PI)) - 90.0F;
		float pitch = (float) (-(Mth.atan2(direction.y, horizontal) * (180.0D / Math.PI)));

		ThrowingDiscEntity disc = new ThrowingDiscEntity(FullFunnyModEntities.THROWING_DISC.get(),
				serverLevel, mob, InteractionHand.MAIN_HAND, thrown);
		// ★ 修复「生物扔出的重盘仍按普通飞盘飞」：重盘的专属寻路（飞到目标头顶 → 悬停 →
		//   垂直下砸）靠 lockedTarget 决定「砸谁」。狼掷盘早就有这一步，但射手这条路径漏了 ——
		//   没锁目标时重盘是「没寻猎附魔 ⇒ 不搜目标 ⇒ 按出手方向平飞」，看起来就是普通飞盘。
		//   和玩家 / 狼掷盘走同一条路：出手这一刻把目标记进实体。
		disc.setLockedTarget(target);
		// ★ 生成位置必须按「朝目标的方向」偏移，不能用 {@code mob.getLookAngle()}：
		//   getLookAngle 取的是 {@code yRot}（移动方向），而射手被贴脸时是后退着投掷的，
		//   yRot 朝身后 ⇒ 飞盘从背后冒出来，看起来像「边前进边往自己后方扔飞盘」。
		Vec3 spawnDir = direction.lengthSqr() > 1.0E-6D ? direction.normalize() : mob.getLookAngle();
		disc.setPos(from.add(spawnDir.scale(0.5D)).add(0.0D, -0.1D, 0.0D));
		// 4 度散布：它们瞄得没玩家准，给玩家留出躲闪空间
		disc.shootFromRotation(mob, pitch, yaw, 0.0F, ThrowingDiscEntity.LAUNCH_SPEED, 4.0F);
		serverLevel.addFreshEntity(disc);

		mob.swing(InteractionHand.MAIN_HAND);
		serverLevel.playSound(null, mob.getX(), mob.getY(), mob.getZ(),
				FullFunnyModSounds.DISC_THROW.get(), SoundSource.HOSTILE, 0.5F, 1.2F);
		return true;
	}

	/** 这只生物是不是「持弓的骷髅」（马 / 凋零骷髅不算）。 */
	public static boolean isBowSkeleton(Mob mob) {
		return mob instanceof AbstractSkeleton skeleton
				&& !(skeleton instanceof net.minecraft.world.entity.monster.skeleton.WitherSkeleton)
				&& skeleton.getMainHandItem().getItem() instanceof net.minecraft.world.item.BowItem;
	}

	/** 这只生物是不是「持弩的猪灵 / 猪灵蛮兵」。 */
	public static boolean isCrossbowPiglin(Mob mob) {
		return mob instanceof AbstractPiglin
				&& mob.getMainHandItem().getItem() instanceof net.minecraft.world.item.CrossbowItem;
	}
}
