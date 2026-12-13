package full_funny.entity;

import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyMod;

/**
 * <b>掷盘射手的战斗表现</b>：始终面朝敌人 + 挨打时按难度概率横向闪避。
 *
 * <h2>为什么需要「面朝敌人」这一层</h2>
 * <p>射手的走位照抄原版 {@code RangedBowAttackGoal}：太远用 {@code navigation.moveTo}
 * 靠近、被贴脸用 {@code navigation} 后退。问题是 {@code MoveControl} 处理
 * {@code MOVE_TO} 时会执行
 * <pre>mob.setYRot(rotlerp(yRot, 移动方向, maxTurn)); mob.yBodyRot = mob.getYRot();</pre>
 * 于是<b>后退时身体被转向了反方向</b> —— 观感就是「背对着敌人撤离、背对着敌人扔飞盘」。
 * 而 goal 的 {@code tick} 跑在 {@code moveControl.tick()} 之前，在里面设朝向会被覆盖。
 *
 * <p>所以这里在 {@link EntityTickEvent.Post}（整只实体 tick 结束、渲染之前）把
 * 渲染用的身体朝向（{@code yBodyRot} / {@code yHeadRot}）拉回目标方向；
 * <b>不动 {@code getYRot()}</b>，那是寻路与移动方向，改了会让后退变成前进。
 *
 * <h2>闪避</h2>
 * <p>玩家要求：敌人在攻击它时，有 15% / 25% / 40%（简单 / 普通 / 困难）的概率
 * <b>左右移动</b>躲避后续攻击，方向相对于敌人的视角（即垂直于「敌人 → 它」的连线）。
 * 实际移动交给 {@link ThrowingDiscMobGoal#requestDodge}，因为只有 goal 知道
 * 当前是否正在走位、要不要让出控制权。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class ArcherCombatEvents {

	private ArcherCombatEvents() {
	}

	/**
	 * 每 tick 收尾时把射手身体掰回目标方向。
	 *
	 * <p>只在<b>真有目标</b>时做：没目标时该正常游荡、正常朝移动方向走。
	 */
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		// 先看有没有目标（字段读取，最便宜）；没有目标时该正常游荡、朝移动方向走。
		LivingEntity target = mob.getTarget();
		if (target == null || !target.isAlive()) {
			return;
		}
		if (!MobDiscEquipment.isArcher(mob)) {
			return;
		}
		// ★ 找盘期间导航正在把它带向地上的飞盘：这里再把身体掰回敌人方向就会和寻路
		//   抢控制权（之前的「捡盘原地转圈」）。这一小段时间让它朝走的方向走，捡到再恢复。
		if (MobDiscEquipment.isSeeking(mob)) {
			return;
		}
		faceTarget(mob, target);
	}

	private static void faceTarget(Mob mob, LivingEntity target) {
		double dx = target.getX() - mob.getX();
		double dz = target.getZ() - mob.getZ();
		if (dx * dx + dz * dz < 1.0E-6D) {
			return;
		}
		// 与 Mob 内部换算口径一致：atan2(dz, dx) 转成 MC 的 yaw（-Z 为 0°）。
		float wanted = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
		// ★ 只改「渲染用的」身体 / 头部朝向，<b>不动 {@code getYRot()}</b>：
		//   {@code yRot} 是寻路与移动方向，MoveControl 每 tick 用它推进；
		//   改了会让「后退」变成「前进」。渲染层吃的正是 yBodyRot / yHeadRot。
		//   这里不做累加限幅：MoveControl 每 tick 会把 yBodyRot 重置成 yRot（后退方向），
		//   累加会被反复抹掉；直接赋值，靠 yBodyRotO（上一 tick 的值）做渲染插值即可平滑。
		mob.yBodyRot = wanted;
		mob.yHeadRot = wanted;
	}

	/**
	 * 挨打时按难度摇一次闪避。
	 *
	 * <p>用 {@link LivingDamageEvent.Post}（伤害<b>已经生效</b>）：这里只是追加一个
	 * 「横向挪开」的动作，不改伤害、不改无敌帧，和伤害数值完全解耦。
	 */
	@SubscribeEvent
	public static void onDamaged(LivingDamageEvent.Post event) {
		if (!(event.getEntity() instanceof Mob mob)) {
			return;
		}
		if (!MobDiscEquipment.isArcher(mob)) {
			return;
		}
		if (!(event.getSource().getEntity() instanceof LivingEntity attacker) || attacker == mob) {
			return;
		}
		float chance = dodgeChance(mob.level().getDifficulty());
		if (chance <= 0.0F || mob.getRandom().nextFloat() >= chance) {
			return;
		}
		int side = mob.getRandom().nextBoolean() ? 1 : -1;
		// 分流：骷髅走 goalSelector 的那条投掷 AI，猪灵走 Brain 的 DiscAttackBehavior。
		MobDiscEquipment.requestDodge(mob, side, attacker);
	}

	/** 闪避概率：简单 15% / 普通 25% / 困难 40%（和平不触发）。 */
	private static float dodgeChance(Difficulty difficulty) {
		return switch (difficulty) {
			case EASY -> 0.15F;
			case NORMAL -> 0.25F;
			case HARD -> 0.40F;
			default -> 0.0F;
		};
	}
}
