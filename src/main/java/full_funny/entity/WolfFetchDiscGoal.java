package full_funny.entity;

import java.util.EnumSet;
import java.util.List;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import full_funny.util.DiscOrbit;

/**
 * 狼<b>扑向飞盘并叼进嘴里</b>（玩家要求）。
 *
 * <p>规则：
 * <ul>
 *   <li>只对<b>自己主人</b>扔出去的飞盘有兴趣（{@link WolfDiscCarry#isOwnersDisc}）；</li>
 *   <li>只在飞盘「还在飞 / 刚落点」时扑 —— 判断方式是实体还没被 {@code discard}、
 *       且没进入回收动画；</li>
 *   <li>叼起来之后：<b>带忠诚</b>的盘立即转成围绕这条狼的跟随形态（
 *       {@link WolfDiscCarry#tryAutoOrbit}），其余留在嘴里等扔。</li>
 * </ul>
 *
 * <p>不占 {@code MOVE} 以外的控制标志、优先级低于狼的追击 / 坐下，避免抢原版 AI。
 */
public class WolfFetchDiscGoal extends Goal {

	/** 搜索半径（格）：飞盘离狼多远才会主动去追。 */
	private static final double SEARCH_RADIUS = 8.0D;

	/** 追近到这个距离内就算叼到（格）。 */
	private static final double CATCH_DISTANCE_SQR = 1.6D * 1.6D;

	/** 追盘时的移动速度倍率。 */
	private static final double SPEED = 1.2D;

	/** 两次尝试之间的冷却（刻），避免飞盘被主人接走后还每刻重新索敌。 */
	private static final int RETRY_COOLDOWN = 10;

	private final Wolf wolf;

	private @Nullable ThrowingDiscEntity target;

	private int cooldown;

	public WolfFetchDiscGoal(Wolf wolf) {
		this.wolf = wolf;
		// 和 {@code WolfThrowDiscGoal} 同理：**不占 flag**。
		// 26.1.2 的 GoalSelector 按插入顺序评估，原版 goal 先插进来，
		// 占 MOVE 只会让我们这条永远抢不到（狼有目标时就去打架、不理飞盘）。
		// 改成在 start 里 disableControlFlag(MOVE)，自己用 navigation 追。
		this.setFlags(EnumSet.noneOf(Goal.Flag.class));
	}

	@Override
	public boolean canUse() {
		if (this.cooldown > 0) {
			this.cooldown--;
			return false;
		}
		if (!WolfDiscCarry.canFetch(this.wolf)) {
			return false;
		}
		this.target = this.findDisc();
		return this.target != null;
	}

	@Override
	public boolean canContinueToUse() {
		if (this.target == null || this.target.isRemoved() || !this.target.isAlive()) {
			return false;
		}
		if (!WolfDiscCarry.canFetch(this.wolf)) {
			return false;
		}
		// 盘已经在回收动画里（要被主人接走）就别抢了。
		return this.target.getCollectTicks() <= 0;
	}

	@Override
	public void start() {
		// 移动权由 {@code WolfDiscEvents#onWolfTick} 的看门狗统一接管（它检测到
		// 这条 Goal 在跑就会禁 MOVE），这里只管把导航指向飞盘。
		if (this.target != null) {
			this.wolf.getNavigation().moveTo(this.target, SPEED);
		}
	}

	@Override
	public void tick() {
		if (this.target == null) {
			return;
		}
		// 飞盘一直在动，每刻重设导航目标才不会追着旧坐标跑。
		this.wolf.getNavigation().moveTo(this.target, SPEED);
		this.wolf.getLookControl().setLookAt(this.target, 30.0F, 30.0F);

		if (this.wolf.distanceToSqr(this.target) <= CATCH_DISTANCE_SQR) {
			this.catchDisc();
		}
	}

	@Override
	public void stop() {
		this.target = null;
		this.wolf.getNavigation().stop();
	}

	/** 叼住：把盘从地上的实体转移进嘴里；忠诚盘直接转跟随形态。 */
	private void catchDisc() {
		ThrowingDiscEntity disc = this.target;
		if (disc == null) {
			return;
		}
		if (!(this.wolf.level() instanceof ServerLevel level)) {
			return;
		}
		ItemStack stack = disc.getDiscStack().copyWithCount(1);
		if (stack.isEmpty()) {
			this.target = null;
			return;
		}
		disc.discard();
		this.target = null;
		this.cooldown = RETRY_COOLDOWN;

		if (WolfDiscCarry.tryAutoOrbit(this.wolf, stack)) {
			// 忠诚盘：直接跟随狼，不留在嘴里。
			level.playSound(null, this.wolf.getX(), this.wolf.getY(), this.wolf.getZ(),
					SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.6F, 1.1F);
			return;
		}

		WolfDiscCarry.putInMouth(this.wolf, stack);
		// ★ 玩家要求：叼到盘（包括主人扔出去落地后被叼回的那枚）⇒ 立刻再扔，不等冷却。
		WolfThrowDiscGoal.onDiscCaught(this.wolf);
		level.playSound(null, this.wolf.getX(), this.wolf.getY(), this.wolf.getZ(),
				SoundEvents.WOLF_SHAKE, SoundSource.NEUTRAL, 0.7F, 1.4F);
	}

	/** 找一枚「主人扔出去、还没被接走」的飞盘，取最近的一枚。 */
	private @Nullable ThrowingDiscEntity findDisc() {
		if (!(this.wolf.level() instanceof ServerLevel level)) {
			return null;
		}
		AABB box = this.wolf.getBoundingBox().inflate(SEARCH_RADIUS);
		List<ThrowingDiscEntity> candidates = level.getEntitiesOfClass(ThrowingDiscEntity.class, box,
				disc -> !disc.isRemoved() && disc.isAlive()
						&& disc.getCollectTicks() <= 0
						&& WolfDiscCarry.isOwnersDisc(this.wolf, disc));
		ThrowingDiscEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		Vec3 self = this.wolf.position();
		for (ThrowingDiscEntity disc : candidates) {
			double distance = disc.position().distanceToSqr(self);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = disc;
			}
		}
		return best;
	}
}
