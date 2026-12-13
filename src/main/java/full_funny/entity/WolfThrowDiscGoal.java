package full_funny.entity;

import java.util.EnumSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import full_funny.init.FullFunnyModEntities;
import full_funny.init.FullFunnyModSounds;
import full_funny.util.CreativeOwner;
import full_funny.util.DiscManualTarget;
import full_funny.util.DiscOrbit;
import full_funny.util.DiscTargeting;
import full_funny.util.OwnerRecentAttack;
import full_funny.util.OwnerThreatTracker;
import full_funny.util.ProjectileImmunity;

/**
 * 狼<b>把嘴里的飞盘扔向目标</b>（玩家要求）。
 *
 * <p>玩家原话：「以后攻击生物时，只要它嘴里叼着飞盘，都会扔飞盘进行攻击（智能点，不会攻击举盾的生物）」。
 * 对应实现：
 * <ul>
 *   <li>嘴里有盘 + 有攻击目标 + 在射程内 + 有视线 ⇒ 蓄力后掷出；</li>
 *   <li><b>目标正在用盾牌格挡时不扔</b>（{@link LivingEntity#isBlocking()}）——
 *       扔了也只是被盾吃掉一次耐久，不如省下这一枚；</li>
 *   <li>掷出的盘主人是这条狼，所以回程会飞回狼主手（见
 *       {@code ThrowingDiscEntity#returnToOwner()}），狼能反复掷。</li>
 *   <li><b>目标判定与主人的环绕飞盘完全一致</b>（{@link #tryDirectedTarget()}）：
 *       不自主找怪，只打点名的 / 准星指着的 / 主人打过的 / 伤害过主人的；</li>
 * </ul>
 *
 * <p>不占控制标志：移动权由 {@code WolfDiscEvents#onWolfTick} 的看门狗接管，
 * 边退边扔，不会被原版近战 / 飞扑 AI 抢走。
 */
public class WolfThrowDiscGoal extends Goal {

	/** 太近了不扔（会把盘砸在自己脚下）。 */
	private static final double MIN_RANGE = 2.0D;

	/** 太远了不扔（等它走近）。 */
	private static final double MAX_RANGE = 16.0D;

	/** 想维持的「拉扯距离」：贴得比这近就往后退，像骷髅那样边退边远程。 */
	private static final double KEEP_DISTANCE = 4.0D;

	/** 后退时的移动速度。 */
	private static final double RETREAT_SPEED = 1.15D;

	/**
	 * 嘴部相对眼睛的偏移（格），对齐客户端 {@code WolfMouthDiscLayer} 的模型位置：
	 * 往前 0.38 格、往下 0.18 格。
	 */
	private static final double MOUTH_FORWARD = 0.38D;
	private static final double MOUTH_DOWN = 0.18D;

	/** 出手前蓄力刻数。 */
	private static final int WINDUP_TICKS = 8;

	/** 两次出手冷却（刻）。 */
	private static final int COOLDOWN_BASE = 12;
	private static final int COOLDOWN_RANDOM = 18;

	/** 自动索敌的扫描间隔（刻）—— 每刻都做 AABB + 视线判定太浪费。 */
	private static final int RETARGET_INTERVAL = 10;

	/** 扔出去后继续保持「远程拉扯」的刻数 —— 等盘飞回嘴里，期间不许原版追击接管。 */
	private static final int HOLD_TICKS = 200;

	private final Wolf wolf;

	private int cooldown;
	private int windup;
	private int holdTicks;
	/** 刚接住飞盘 ⇒ 下一 tick 不走冷却 / 蓄力，直接扔出去。 */
	private boolean instantThrow;
	private int retargetCooldown;
	private @Nullable LivingEntity target;

	public WolfThrowDiscGoal(Wolf wolf) {
		this.wolf = wolf;
		// ★ 玩家要求「嘴里叼着盘时像骷髅一样远程拉扯，不要扑上去」。
		//
		// 这里<b>不能靠占 MOVE 来抢</b>：26.1.2 的 {@code GoalSelector} 内部是
		// {@code ObjectLinkedOpenHashSet}，goal 是<b>按插入顺序</b>评估的，不是按 priority 排序。
		// 原版 goal 在 {@code Wolf#registerGoals} 里就先插进去了，所以我们后加的 goal
		// 永远排在 {@code LeapAtTargetGoal}（4）/ {@code MeleeAttackGoal}（5）后面 ——
		// 只要狼有目标，它们先启动并占住 MOVE，我们的 goal 连 start 都进不去。
		//
		// 所以改成官方给的正路：goal **不占任何 flag**（保证自己一定能启动），
		// 在 {@link #start()} 里 {@code disableControlFlag(MOVE)} 把原版所有吃 MOVE 的 goal
		// 一次性关掉（近战追击 / 飞扑 / 跟随），再自己用 navigation 驱动走位。
		this.setFlags(EnumSet.noneOf(Goal.Flag.class));
	}

	/**
	 * <b>飞盘回到嘴里 ⇒ 立刻再扔一发</b>（玩家要求：狼扔盘频率太低）。
	 *
	 * <p>只在服务端生效；清掉出手冷却与「等盘回嘴」的保持计时，
	 * 把下一发的蓄力压到 1 刻。若 Goal 正在跑就直接改 windup；
	 * 若已经停了，就靠 {@link #instantThrow} 让下一次 {@link #start()} 跳过蓄力。
	 *
	 * <p>目标仍按原来的「玩家指定 / 打过玩家 / 攻击过玩家的」规则挑 ——
	 * 这里只取消时间等待，不扩大索敌范围。
	 */
	public static void onDiscCaught(Wolf wolf) {
		if (wolf == null || wolf.level().isClientSide()) {
			return;
		}
		for (WrappedGoal wrapped : wolf.goalSelector.getAvailableGoals()) {
			if (wrapped.getGoal() instanceof WolfThrowDiscGoal goal) {
				goal.cooldown = 0;
				goal.holdTicks = 0;
				goal.instantThrow = true;
				if (wrapped.isRunning()) {
					goal.windup = 1; // tick() 里 --windup 到 0 ⇒ 当 tick 出手
				}
				return;
			}
		}
	}

	@Override
	public void start() {
		this.windup = this.instantThrow ? 1 : WINDUP_TICKS;
		this.instantThrow = false;
		// 移动权由 {@code WolfDiscEvents#onWolfTick} 的看门狗统一禁用 / 归还
		// （它跑在 EntityTickEvent.Pre，比 goalSelector 早，不会被「本轮已占位」影响）。
		if (this.target != null) {
			this.wolf.getLookControl().setLookAt(this.target, 30.0F, 30.0F);
			this.maintainDistance();
		}
	}

	@Override
	public boolean canUse() {
		if (this.cooldown > 0) {
			this.cooldown--;
			return false;
		}
		if (!WolfDiscCarry.hasDisc(this.wolf)) {
			return false;
		}
		// 被主人叫坐下了就老实待着，别还站在原地扔盘。
		if (this.wolf.isOrderedToSit()) {
			return false;
		}
		// 濒死时不接管移动权 —— 让原版 TamableAnimalPanicGoal 带它逃命，
		// 否则 disableControlFlag(MOVE) 会把逃跑也一起关掉。
		if (this.wolf.getHealth() < this.wolf.getMaxHealth() * 0.25F) {
			return false;
		}
		// ★ 注意：这里<b>不能</b>因为「忠诚盘已部署（正在环绕）」就退出。
		//   一退出就没人禁 MOVE 了，狼会退回原版行为去扑咬目标。
		//   环绕中的盘只是「不扔」（在 tick 里跳过出手），拉扯走位照旧。
		// ★ 目标<b>只</b>认这三类：玩家指定 / 玩家攻击过 / 攻击玩家的。
		//   不读 wolf.getTarget() —— 那个可能来自「怪打了狼」（原版 HurtByTargetGoal），
		//   不在玩家要求的范围里，否则狼会替自己报仇。
		LivingEntity candidate = this.tryDirectedTarget();
		if (candidate == null || !candidate.isAlive() || candidate.isRemoved()) {
			return false;
		}
		// 注意：对手举盾时**不退出**这条 Goal —— 退出就等于把 MOVE 还给近战 AI，
		// 狼会扑上去空咬。这里继续占着，只在 tick 里「不扔、拉开距离」。
		if (!this.inRange(candidate)) {
			return false;
		}
		if (!this.wolf.hasLineOfSight(candidate)) {
			return false;
		}
		this.target = candidate;
		return true;
	}

	@Override
	public boolean canContinueToUse() {
		// ★ 被主人命令坐下 ⇒ 立刻结束走位，否则 tick 会继续调 navigation 让坐着的狼滑走。
		if (this.wolf.isOrderedToSit()) {
			return false;
		}
		if (this.windup <= 0 || this.target == null) {
			return false;
		}
		if (!this.target.isAlive() || this.target.isRemoved()) {
			return false;
		}
		// ★ 普通盘扔出去后主手就空了，但盘还要飞一段才回嘴 ——
		//   这段 HOLD_TICKS 里 Goal 继续跑（不扔但继续拉扯），免得 MOVE 被原版追击抢走，
		//   表现成「叼着普通盘还是会冲上去」。忠诚盘的主手「母盘」一直在，天然不受影响。
		if (this.holdTicks > 0) {
			this.holdTicks--;
		} else if (!WolfDiscCarry.hasDisc(this.wolf)) {
			return false;
		}
		return this.inRange(this.target) && this.wolf.hasLineOfSight(this.target);
	}

	@Override
	public void tick() {
		if (this.target == null) {
			return;
		}
		// ★ goal 一旦 running 就不会再走 canUse()，而共享表只在 accept() 时登记一次 ——
		//   不在这里续期的话，SHARE_TICKS（5 秒）一过队友就查不到这只目标，
		//   表现成「一只狗在拉扯，其它狗却不跟上来砸盘」。
		if (this.wolf.level() instanceof ServerLevel level) {
			WolfDiscTargetShare.share(this.wolf, this.target, level.getGameTime());
		}
		this.wolf.getLookControl().setLookAt(this.target, 30.0F, 30.0F);
		this.maintainDistance();
		// 忠诚盘正在环绕：它自己在飞、自己打，这里就不重复扔了 ——
		// 但**不能退出 Goal**，否则狼会退回原版行为扑上去咬。
		if (DiscOrbit.isDeployed(this.wolf.getMainHandItem())) {
			this.windup = WINDUP_TICKS;
			return;
		}
		// ★ 智能：对手正举着盾 ⇒ 这一发会被盾白吃，蓄力一直挂着重来，等它放下盾再扔。
		if (this.isShielding(this.target)) {
			this.windup = WINDUP_TICKS;
			return;
		}
		// 贴脸时先退开（会砸自己脚下），蓄力挂起重来。
		if (this.tooCloseToThrow(this.target)) {
			this.windup = WINDUP_TICKS;
			return;
		}
		if (--this.windup > 0) {
			return;
		}
		this.throwDisc();
		this.cooldown = COOLDOWN_BASE + this.wolf.getRandom().nextInt(COOLDOWN_RANDOM);
		// ★ 不要置 0：那会让 Goal 立刻结束、看门狗归还 MOVE，狼又冲上去。
		//   保持 running（继续拉扯、不再出手），直到盘回嘴或 HOLD_TICKS 到时。
		//   下一发间隔直接用冷却值，免得扔得太密。
		this.windup = this.cooldown;
	}

	/**
	 * 和目标保持投掷距离。
	 *
	 * <p>玩家要求「嘴里有盘时不要先扑上去咬一口」：这条 Goal 占着 {@code MOVE}，
	 * 所以只要它还在跑，原版近战就拿不到移动权。目标贴太近时主动后退，
	 * 让狼看起来像「叼着盘绕圈、找准时机扔出去」，而不是冲上去啃。
	 */
	private void maintainDistance() {
		if (this.target == null) {
			return;
		}
		double distanceSqr = this.wolf.distanceToSqr(this.target);
		if (distanceSqr >= KEEP_DISTANCE * KEEP_DISTANCE) {
			// 已经够远：站住不动，靠这条 Goal 占住 MOVE 防止近战 AI 接管。
			this.wolf.getNavigation().stop();
			return;
		}
		Vec3 away = this.wolf.position().subtract(this.target.position());
		if (away.lengthSqr() < 1.0E-4D) {
			away = this.wolf.getLookAngle().reverse();
		}
		if (away.lengthSqr() < 1.0E-4D) {
			away = new Vec3(0.0D, 0.0D, 1.0D);
		}
		Vec3 destination = this.wolf.position().add(away.normalize().scale(KEEP_DISTANCE));
		this.wolf.getNavigation().moveTo(destination.x, destination.y, destination.z, RETREAT_SPEED);
	}

	@Override
	public void stop() {
		this.wolf.getNavigation().stop();
		this.target = null;
		this.windup = 0;
		this.holdTicks = 0;
	}

	/** 这条狼当前正在（远程拉扯）追的目标 —— 给队友包抄时定位用。 */
	public static @Nullable LivingEntity currentTarget(Wolf wolf) {
		for (WrappedGoal wrapped : wolf.goalSelector.getAvailableGoals()) {
			if (wrapped.isRunning() && wrapped.getGoal() instanceof WolfThrowDiscGoal goal) {
				return goal.target;
			}
		}
		return null;
	}

	/**
	 * 挑目标：<b>完全复用环绕飞盘的判定</b>（玩家要求）。
	 *
	 * <p>玩家明确限定：<b>只</b>攻击「玩家指定 / 玩家攻击过 / 攻击玩家」这三类，不主动找怪，
	 * 也不替自己报仇（不读 {@code wolf.getTarget()}，那可能来自原版 HurtByTargetGoal）。
	 * 对应环绕盘的分支 2 / 2.5 / 3：
	 * <ol>
	 *   <li>主人（玩家）主动攻击过的生物（分支 2）；</li>
	 *   <li>真的伤害过主人的生物（分支 2.5）；</li>
	 *   <li>主人右键点名的（CLICK）/ 准星看着的（LOOK）生物（分支 3）；</li>
	 *   <li><b>队友正在打的目标</b>：附近别的叼盘狗已经锁到的那只（玩家要求「会跟上去帮忙」）。</li>
	 * </ol>
	 * 被玩家潜行右键「取消」的目标一律跳过（连队友的共享记录一起清），四条都不命中就待命。
	 */
	private @Nullable LivingEntity tryDirectedTarget() {
		if (this.retargetCooldown > 0) {
			this.retargetCooldown--;
			return null;
		}
		this.retargetCooldown = RETARGET_INTERVAL;
		if (!(this.wolf.level() instanceof ServerLevel level)) {
			return null;
		}
		LivingEntity owner = this.wolf.getOwner();
		if (!(owner instanceof ServerPlayer player)) {
			return null;
		}

		// ★ 玩家要求：叼盘狗和环绕飞盘<b>用同一套索敌</b>（完全按 discSeekMode）。
		// 「对我索敌」= 攻击正以主人为攻击目标的生物（mob.getTarget() == owner）。
		full_funny.FullFunnyConfig.DiscSeekMode seekMode = full_funny.FullFunnyConfig.discSeekMode();
		// ★ LOOK（我观看）模式只认准星：不做「主动攻击 / 被攻击」索敌
		//   （视线移开就已经取消目标，见 OrbitingDiscEntity#findTarget 同一规则）。
		boolean lookMode = seekMode == full_funny.FullFunnyConfig.DiscSeekMode.LOOK;
		if (seekMode == full_funny.FullFunnyConfig.DiscSeekMode.TARGET_ME) {
			LivingEntity hostile = DiscTargeting.targetingOwner(player, MAX_RANGE);
			if (hostile != null && this.isValidDiscTarget(hostile, owner) && this.inRange(hostile)) {
				return this.accept(hostile);
			}
		}

		// ★ 带时效：只追「主人刚刚在打」的那只，不用永久的 lastHurtMob
		//   （否则很久以前砍过的怪会被刚放出来的盘盯上，见 OwnerRecentAttack）。
		LivingEntity recentlyAttacked = lookMode ? null : OwnerRecentAttack.recentlyAttacked(player);
		if (recentlyAttacked != null && this.isValidDiscTarget(recentlyAttacked, owner)
				&& this.inRange(recentlyAttacked)) {
			return this.accept(recentlyAttacked);
		}
		LivingEntity threat = lookMode ? null : OwnerThreatTracker.resolveCurrentThreat(level, player, MAX_RANGE);
		if (threat != null && this.isValidDiscTarget(threat, owner) && this.inRange(threat)) {
			return this.accept(threat);
		}
		// 和环绕盘同款：按「我观看 / 我右键」指定目标；TARGET_ME 已在上面对待。
		if (seekMode == full_funny.FullFunnyConfig.DiscSeekMode.CLICK) {
			LivingEntity clicked = DiscManualTarget.resolve(player);
			if (clicked != null && this.isValidDiscTarget(clicked, owner) && this.inRange(clicked)) {
				return this.accept(clicked);
			}
		} else if (seekMode == full_funny.FullFunnyConfig.DiscSeekMode.LOOK) {
			LivingEntity looked = DiscTargeting.lockTarget(player, MAX_RANGE);
			if (looked != null && this.isValidDiscTarget(looked, owner) && this.inRange(looked)
					&& !looked.isInvisible()) {
				return this.accept(looked);
			}
		}
		// ★ 队友帮忙：附近别的叼盘狗正在打的目标，跟上去一起远程拉扯。
		LivingEntity allyTarget = WolfDiscTargetShare.findNearbyTarget(this.wolf, MAX_RANGE, level.getGameTime());
		if (allyTarget != null && this.isValidDiscTarget(allyTarget, owner) && this.inRange(allyTarget)) {
			return this.accept(allyTarget);
		}
		// ★ 和环绕盘一样：到这里还没有就待命，绝不自己找怪。
		return null;
	}

	/** 采纳这个目标并登记到共享表，让附近的其它叼盘狗也能跟上来。 */
	private LivingEntity accept(LivingEntity target) {
		WolfDiscTargetShare.share(this.wolf, target, this.wolf.level().getGameTime());
		return target;
	}

	/** 目标合法性：与 {@code OrbitingDiscEntity#isValidTarget} 同口径。 */
	private boolean isValidDiscTarget(LivingEntity target, LivingEntity owner) {
		if (target == owner || !target.isAlive() || target.isRemoved() || target.isSpectator()) {
			return false;
		}
		if (target instanceof net.minecraft.world.entity.OwnableEntity ownable
				&& ownable.getOwner() == owner) {
			return false;
		}
		if (target.isAlliedTo(owner)) {
			return false;
		}
		if (owner instanceof ServerPlayer player && DiscManualTarget.isSuppressed(player, target)) {
			// 玩家取消了这只 ⇒ 连队友的共享记录一起清，别的狗立刻停手。
			WolfDiscTargetShare.clear(target);
			return false;
		}
		if (DiscOrbit.isUnderwaterTarget(target)) {
			return false;
		}
		return !(this.wolf.level() instanceof ServerLevel level
				&& ProjectileImmunity.isImmune(level, target));
	}

	/** 对手是不是正举着盾（格挡中）。 */
	private boolean isShielding(LivingEntity candidate) {
		return candidate.isBlocking() && candidate.getUseItem().is(net.minecraft.world.item.Items.SHIELD);
	}

	/**
	 * 够不够得着（只判上限）。
	 *
	 * <p>「太近」不能当成退出条件 —— 一退出就把 {@code MOVE} 还给近战 AI，狼会扑上去咬。
	 * 贴脸的情况交给 {@link #maintainDistance()} 后退处理。
	 */
	private boolean inRange(LivingEntity candidate) {
		double distanceSqr = this.wolf.distanceToSqr(candidate);
		return distanceSqr <= MAX_RANGE * MAX_RANGE;
	}

	/** 现在这个距离扔出去会不会砸自己脚下。 */
	private boolean tooCloseToThrow(LivingEntity candidate) {
		return this.wolf.distanceToSqr(candidate) < MIN_RANGE * MIN_RANGE;
	}

	/** 从嘴里取盘、扣 1 点耐久，朝目标掷出（与玩家/怪物掷盘同一条 {@code shootFromRotation} 路径）。 */
	private void throwDisc() {
		if (!(this.wolf.level() instanceof ServerLevel serverLevel) || this.target == null) {
			return;
		}
		ItemStack held = this.wolf.getMainHandItem();
		if (!(held.getItem() instanceof full_funny.item.ThrowingDiscItem)) {
			return;
		}
		ItemStack thrown = held.copyWithCount(1);
		// ★ 玩家要求：主人是创造模式的狗使用飞盘时不消耗任何耐久。
		//   狗身上没有「创造模式」状态，按「飞盘的口粮来自谁」判定：看狗的主人是不是创造玩家；
		//   是的话这一枚直接按原耐久出手，飞行期磨损也在 ThrowingDiscEntity#wearOut 统一豁免。
		if (thrown.isDamageableItem() && !CreativeOwner.hasInfiniteMaterials(this.wolf)) {
			int nextDamage = thrown.getDamageValue() + 1;
			if (nextDamage >= thrown.getMaxDamage()) {
				WolfDiscCarry.clearMouth(this.wolf);
				serverLevel.playSound(null, this.wolf.getX(), this.wolf.getY(), this.wolf.getZ(),
						SoundEvents.ITEM_BREAK.value(), SoundSource.NEUTRAL, 0.7F, 1.0F);
				return;
			}
			thrown.setDamageValue(nextDamage);
		}
		held.shrink(1);
		WolfDiscCarry.putInMouth(this.wolf, held.isEmpty() ? ItemStack.EMPTY : held);

		Vec3 from = this.wolf.getEyePosition();
		Vec3 aim = this.target.getBoundingBox().getCenter();
		Vec3 direction = aim.subtract(from);
		double horizontal = Math.sqrt(direction.x * direction.x + direction.z * direction.z);
		float yaw = (float) (Mth.atan2(direction.z, direction.x) * (180.0D / Math.PI)) - 90.0F;
		float pitch = (float) (-(Mth.atan2(direction.y, horizontal) * (180.0D / Math.PI)));

		ThrowingDiscEntity disc = new ThrowingDiscEntity(FullFunnyModEntities.THROWING_DISC.get(),
				serverLevel, this.wolf, WolfDiscCarry.throwingHand(), thrown);
		// ★ 从<b>嘴里</b>出手，不能用 wolf.getLookAngle()：那是 yRot（移动方向），
		//   狼边走边回头扔时它指向身后，飞盘就会从背上 / 屁股上方冒出来（玩家截图）。
		//   改用「眼睛 → 目标」这条真正在瞄的方向，偏移走到嘴的位置。
		Vec3 spawnDir = direction.lengthSqr() > 1.0E-6D
				? direction.normalize() : this.wolf.getLookAngle();
		disc.setPos(from.add(spawnDir.scale(MOUTH_FORWARD)).add(0.0D, -MOUTH_DOWN, 0.0D));
		// ★ 和玩家扔盘走同一条路：先把目标记进实体。
		//   重盘的专属寻路（飞到目标头顶 → 悬停 → 垂直下砸）靠 lockedTarget 决定「砸谁」；
		//   少了这一步，它就退化成普通直线 / 反弹轨迹。
		disc.setLockedTarget(this.target);
		// 3 度散布：狼比玩家稍微不准一点。
		disc.shootFromRotation(this.wolf, pitch, yaw, 0.0F, ThrowingDiscEntity.LAUNCH_SPEED, 3.0F);
		serverLevel.addFreshEntity(disc);

		this.wolf.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
		serverLevel.playSound(null, this.wolf.getX(), this.wolf.getY(), this.wolf.getZ(),
				FullFunnyModSounds.DISC_THROW.get(), SoundSource.NEUTRAL, 0.5F, 1.3F);
		// 出手后盘要飞一段才回嘴，这段时间内照样由这条 Goal 占着走位。
		this.holdTicks = HOLD_TICKS;
	}
}
