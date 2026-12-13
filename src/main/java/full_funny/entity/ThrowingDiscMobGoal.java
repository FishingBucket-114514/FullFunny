package full_funny.entity;

import java.util.EnumSet;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import full_funny.init.FullFunnyModEntities;
import full_funny.item.ThrowingDiscItem;

/**
 * 持飞盘生物的投掷 AI —— <b>行为逐行对齐原版骷髅的 {@code RangedBowAttackGoal}</b>。
 *
 * <h2>为什么照抄弓 AI</h2>
 * <p>之前这条 AI 刻意不占控制标志（想「边追边扔」），于是僵尸的 {@code ZombieAttackGoal}、
 * 骷髅的 {@code MeleeAttackGoal}、26.1.2 的 {@code SpearUseGoal} 照样占着 {@code MOVE+LOOK}
 * 把怪一路贴到玩家脸上打近战；后来又额外加了一个「射手站位」goal 去抢标志，
 * 仍然要和原版 AI 争插入顺序，观感时好时坏。
 *
 * <p>原版骷髅根本没有「躲避」goal，也没有近战 goal —— 它只有一个占
 * {@code MOVE+LOOK} 的 {@code RangedBowAttackGoal}，走位规则全在里面：
 * <ul>
 *   <li>距离 &gt; 射程，或看不见目标 ⇒ {@code moveTo(target)} 靠近；</li>
 *   <li>射程内且连续看见 20 刻 ⇒ {@code getNavigation().stop()} 站定；</li>
 *   <li>站定后进入 strafe 走位循环（每 20 刻随机换向），
 *       当距离 &lt; 射程的 25% 时置 {@code strafingBackwards = true}
 *       ⇒ {@code getMoveControl().strafe(-0.5F, ...)} <b>朝后退</b>。</li>
 * </ul>
 * 那就是玩家看到的「骷髅被贴脸会往后挪」的来源。本类把这一整套原样搬过来，
 * 只把「拉弓 → 射箭」换成「举臂蓄力 → 扔飞盘」，于是持飞盘生物的行为与骷髅完全一致。
 *
 * <p>配合 {@code MobDiscEquipment.stripMeleeGoals} 移除近战 goal（骷髅本来就没有），
 * 这条 AI 成为唯一的移动来源：远处靠近 → 射程内站定 → 被贴脸后退，绝不近战。
 *
 * <p>「是不是射手」用 persistent data 标记（{@link MobDiscEquipment#isArcher}），
 * 而不是「此刻手里有没有飞盘」—— 飞盘掷出后主手为空、要等它回旋回手，
 * 这期间仍然要保持射手的走位与距离，不能退化成只会发呆或贴脸的普通怪。
 */
public class ThrowingDiscMobGoal extends Goal {

	/** 移动速度倍率，与原版骷髅弓 AI 一致。 */
	private static final double SPEED_MODIFIER = 1.0D;

	/**
	 * 太近不出手（格）：只是不想把飞盘糊在自己脚下。
	 *
	 * <p>原版骷髅贴脸也照样射箭，所以这个下限放得很低；真正的「拉开距离」
	 * 交给下面 strafe 的后退分支处理。
	 */
	private static final double MIN_RANGE = 2.5D;

	/** 出手前的蓄力刻数（举臂动作）。 */
	private static final int WINDUP_TICKS = MobDiscThrower.WINDUP_TICKS;

	private final Mob mob;

	private LivingEntity target;

	/** 出手冷却（刻）。 */
	private int cooldown;

	/** 蓄力剩余刻数。 */
	private int windup;

	/** 连续「看得见目标」的刻数，与原版弓 AI 的 {@code seeTime} 同义。 */
	private int seeTime;

	/** strafe 走位方向，与原版弓 AI 同名字段语义完全一致。 */
	private boolean strafingClockwise;
	private boolean strafingBackwards;
	private int strafingTime = -1;

	/** 闪避剩余刻数 / 冷却 / 方向（+1 右、-1 左）/ 触发闪避的攻击者。 */
	private int dodgeTicks;
	private int dodgeCooldown;
	private int dodgeSide = 1;
	private LivingEntity dodgeFrom;

	/**
	 * 闪避持续刻数：10 刻（0.5 秒）刚好横移一小段，不会一路滑出去。
	 */
	private static final int DODGE_TICKS = 10;

	/** 两次闪避之间的冷却（刻）：1.5 秒，避免连续挨打时疯狂抽搐。 */
	private static final int DODGE_COOLDOWN = 30;

	/** 每次闪避横移的距离（格）。 */
	private static final double DODGE_DISTANCE = 3.5D;

	/** 闪避时的移动速度倍率：比正常走位快一点，看起来像「侧步滑开」。 */
	private static final double DODGE_SPEED = 1.35D;

	public ThrowingDiscMobGoal(Mob mob) {
		this.mob = mob;
		// ★ 与原版 RangedBowAttackGoal 完全一致：占 MOVE + LOOK，自己负责走位与朝向。
		//   正因为占了 MOVE，近战 AI 才抢不到移动控制（再配合 stripMeleeGoals 更彻底）。
		this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
	}

	@Override
	public boolean canUse() {
		if (!MobDiscEquipment.isArcher(this.mob) || MobDiscEquipment.isSeeking(this.mob)) {
			return false;
		}
		LivingEntity candidate = this.mob.getTarget();
		if (candidate == null || !candidate.isAlive() || candidate.isRemoved()) {
			return false;
		}
		this.target = candidate;
		return true;
	}

	@Override
	public boolean canContinueToUse() {
		return this.target != null && this.target.isAlive() && !this.target.isRemoved()
				&& MobDiscEquipment.isArcher(this.mob) && !MobDiscEquipment.isSeeking(this.mob)
				&& this.mob.getTarget() == this.target;
	}

	@Override
	public void start() {
		this.mob.setAggressive(true);
	}

	@Override
	public void stop() {
		this.mob.setAggressive(false);
		this.target = null;
		this.seeTime = 0;
		this.windup = 0;
		this.strafingTime = -1;
		this.dodgeTicks = 0;
		this.mob.getNavigation().stop();
	}

	/** 走位与冷却都按刻推进，不能每 2 刻才更新一次。 */
	@Override
	public boolean requiresUpdateEveryTick() {
		return true;
	}

	@Override
	public void tick() {
		LivingEntity target = this.mob.getTarget();
		if (target == null) {
			return;
		}
		this.target = target;

		double targetDistSqr = this.mob.distanceToSqr(target.getX(), target.getY(), target.getZ());
		// ★ 射程取决于手里飞盘的飞行范围（铜 24 / 铁 32 / 钻石 40 / 金 64…），不再固定 15 格。
		//   飞盘脱手飞行期间 attackRadius 会读缓存，射程保持不变。
		float attackRadius = MobDiscThrower.attackRadius(this.mob);
		double attackRadiusSqr = attackRadius * attackRadius;
		boolean hasLineOfSight = this.mob.getSensing().hasLineOfSight(target);
		boolean hadLineOfSight = this.seeTime > 0;
		if (hasLineOfSight != hadLineOfSight) {
			this.seeTime = 0;
		}
		if (hasLineOfSight) {
			this.seeTime++;
		} else {
			this.seeTime--;
		}

		// ===== 闪避优先：刚挨打的那 10 刻先横向滑开 =====
		if (this.dodgeCooldown > 0) {
			this.dodgeCooldown--;
		}
		if (this.dodgeTicks > 0) {
			this.dodgeTicks--;
			this.stepDodge();
			this.strafingTime = -1;
		} else if (targetDistSqr > attackRadiusSqr || this.seeTime < 20) {
			// 太远 / 还看不清 ⇒ 先贴近（与原版弓 AI 完全一致）。
			this.mob.getNavigation().moveTo(target, SPEED_MODIFIER);
			this.strafingTime = -1;
		} else {
			// 射程内且视线稳定 ⇒ 站定，转入 strafe 走位（横向绕圈）。
			// ★ 这里<b>不再用 navigation 快速后退</b>：之前为了绕开溺尸的
			//   {@code DrownedMoveControl}（忽略 STRAFE）改成导航退到 10 格外，
			//   结果观感是「第二次开始往后跑」，还会和下面的 strafe 后退叠加。
			//   现在飞盘变种只剩骷髅 / 猪灵，没有溺尸，直接回到原版做法：
			//   站定 + strafe；太近时由下面 strafe 的 {@code strafingBackwards} 小幅后撤。
			this.mob.getNavigation().stop();
			this.strafingTime++;
		}

		if (this.strafingTime >= 20) {
			if (this.mob.getRandom().nextFloat() < 0.3F) {
				this.strafingClockwise = !this.strafingClockwise;
			}
			if (this.mob.getRandom().nextFloat() < 0.3F) {
				this.strafingBackwards = !this.strafingBackwards;
			}
			this.strafingTime = 0;
		}

		if (this.strafingTime > -1) {
			if (targetDistSqr > attackRadiusSqr * 0.75F) {
				this.strafingBackwards = false;
			} else if (targetDistSqr < attackRadiusSqr * 0.25F) {
				this.strafingBackwards = true;
			}
			this.mob.getMoveControl().strafe(this.strafingBackwards ? -0.5F : 0.5F,
					this.strafingClockwise ? 0.5F : -0.5F);
		}
		this.mob.getLookControl().setLookAt(target, 30.0F, 30.0F);

		// ===== 出手：举臂蓄力 → 扔飞盘 =====
		if (this.cooldown > 0) {
			this.cooldown--;
		}
		if (this.windup > 0) {
			if (--this.windup == 0) {
				this.cooldown = MobDiscThrower.throwAt(this.mob, this.target)
						? MobDiscThrower.cooldownTicks(this.mob)
						: 5;
			}
			return;
		}
		if (this.cooldown <= 0 && MobDiscThrower.canThrow(this.mob) && hasLineOfSight
				&& targetDistSqr <= attackRadiusSqr
				&& targetDistSqr >= MIN_RANGE * MIN_RANGE) {
			// ★ 末影飞盘走连发档（1 刻蓄力），其余飞盘照旧 8 刻。
			this.windup = MobDiscThrower.windupTicks(this.mob);
		}
	}

	/**
	 * 请求一次横向闪避（由 {@link ArcherCombatEvents} 在挨打时按难度概率调用）。
	 *
	 * @param side     {@code +1} / {@code -1}，左右各一半
	 * @param attacker 打它的那只生物 —— 横移方向垂直于「它 → 攻击者」的连线，
	 *                 也就是<b>从攻击者视角看过去的左右</b>
	 */
	public void requestDodge(int side, LivingEntity attacker) {
		if (this.dodgeCooldown > 0 || this.dodgeTicks > 0) {
			return;
		}
		this.dodgeSide = side >= 0 ? 1 : -1;
		this.dodgeFrom = attacker;
		this.dodgeTicks = DODGE_TICKS;
		this.dodgeCooldown = DODGE_COOLDOWN;
	}

	/** 闪避这一步：朝「垂直于攻击者视线」的方向横移一小段。 */
	private void stepDodge() {
		LivingEntity from = this.dodgeFrom != null ? this.dodgeFrom : this.target;
		if (from == null) {
			return;
		}
		double dx = this.mob.getX() - from.getX();
		double dz = this.mob.getZ() - from.getZ();
		double length = Math.sqrt(dx * dx + dz * dz);
		if (length < 1.0E-4D) {
			return;
		}
		// (dx, dz) 是「攻击者 → 射手」的水平方向，旋转 90° 就是左右。
		double sideX = -dz / length * this.dodgeSide;
		double sideZ = dx / length * this.dodgeSide;
		double x = this.mob.getX() + sideX * DODGE_DISTANCE;
		double z = this.mob.getZ() + sideZ * DODGE_DISTANCE;
		this.mob.getNavigation().moveTo(x, this.mob.getY(), z, DODGE_SPEED);
	}

}
