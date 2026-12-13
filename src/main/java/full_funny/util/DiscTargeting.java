package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * <b>「玩家准星指着谁」—— 飞盘的锁定目标查询。</b>
 *
 * <p>两处共用同一套判定，保证「看到的」和「锁到的」完全一致：
 * <ul>
 *   <li><b>服务端</b>：{@code ThrowingDiscItem#use} 出手那一帧查一次，把结果交给
 *       {@code ThrowingDiscEntity#setLockedTarget}，于是飞盘会「优先到玩家发射时所看的生物上方」；</li>
 *   <li><b>客户端</b>：快捷栏右侧的射程指示器每帧查一次，判断要不要画飞盘图标（在射程内）
 *       还是图一那张灰色图标（超出射程）。</li>
 * </ul>
 *
 * <h3>两级判定（修「对着远处生物扔却去追身边怪」）</h3>
 * <ol>
 *   <li>{@link #lookedAt} —— 精确射线：眼睛 → 视线方向，先被方块挡住就截断，再从这段线段上
 *       找最近的可选中生物。这是「真正看着」的那一只。</li>
 *   <li>{@link #frontTarget} —— 射线失败时的兜底：视线 <b>±10°</b> 锥内<b>最贴准心</b>的生物
 *       （角度优先、距离只做并列次级键）。
 *       远处的生物在屏幕上只有几个像素宽、射线很容易从它边缘擦过去（实体边界 / 移动插值都会让
 *       {@code ProjectileUtil} 判空），这时精确射线返回 {@code null}，旧代码就退回去用
 *       「飞盘身边 20 格内最近的生物」—— 于是玩家明明瞄着 30 格外的怪，飞盘却掉头去追
 *       自己脚边那只（甚至侧后方）。兜底用玩家<b>眼睛到目标实体中心</b>的夹角判定，
 *       比细射线宽容得多，同时仍然只认「正前方」，不会乱锁旁边 / 身后的怪。</li>
 * </ol>
 *
 * <p><b>贴身与友军不算「看着」</b>：{@link #MIN_TARGET_DISTANCE} 格内（多半是挡路的宠物 /
 * 被推挤的怪）以及主人自己的驯服宠物、同队成员都会被跳过 —— 否则射线先命中它们，
 * 飞盘就会去追「身边的生物」。
 */
public final class DiscTargeting {

	/** 比这更近的生物不算「看着」：它是贴身挡路的，不是玩家在瞄的目标。 */
	private static final double MIN_TARGET_DISTANCE = 1.5D;

	/** 兜底锥形判定的半角（10°）对应的 cos 值。 */
	public static final double FRONT_TARGET_DOT = Math.cos(Math.toRadians(10.0D));

	/**
	 * 视角并列容差：两只生物与准心的夹角余弦差不超过这个值就算「同样贴准心」，此时才比距离。
	 * 0.0005 对应约 0.18°，远小于玩家能分辨的像素差，不会把明显偏开的目标当并列。
	 */
	private static final double ANGLE_TIE_EPS = 0.0005D;

	/**
	 * 指示器 / 声波共用的探测射线长度。
	 *
	 * <p>必须明显长于最长射程（金 64 + 满级寻猎 3 = 67），否则「超出射程」的目标
	 * 根本进不了射线，就分不出「打不着」和「没瞄人」。取 80 留足余量。
	 */
	public static final double PROBE_RANGE = 80.0D;

	private DiscTargeting() {
	}

	/**
	 * 玩家准星<b>打在方块上</b>的那个点（对着地面 / 墙扔）。
	 *
	 * <p>给重盘定落点用：路径上没有生物时，飞盘会「飞到这一点正上方 → 原地升起 → 垂直砸落」，
	 * 于是扔哪落哪，不会像以前那样先飞高、再往前滑一大段才落地。
	 *
	 * @param range 最远看多少格（与出手锁定同一口径）
	 * @return 射线一路没碰到方块（对着天空 / 空旷远处）时返回 {@code null}
	 */
	public static @Nullable Vec3 aimedBlock(Player player, double range) {
		if (player == null || player.level() == null || range <= 0.0D) {
			return null;
		}
		Vec3 eye = player.getEyePosition(1.0F);
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(range));
		BlockHitResult hit = player.level().clipIncludingBorder(new ClipContext(eye, end,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		return hit.getType() == HitResult.Type.MISS ? null : hit.getLocation();
	}

	/**
	 * 玩家视线上最近的生物。
	 *
	 * @param range 最远看多少格（飞盘用 {@code ThrowingDiscEntity.reachRange}：材质射程 + 寻猎）
	 * @return 没有生物 / 被方块挡住 / 玩家已失效时返回 {@code null}
	 */
	public static @Nullable LivingEntity lookedAt(Player player, double range) {
		return probe(player, range).target();
	}

	/**
	 * 一次射线探测的完整结果。
	 *
	 * <p>拆成两部分是修 BUG 的关键：以前只知道「有没有锁到生物」，于是准星压在
	 * <b>船 / 展示框 / 矿车</b> 这类非生物实体上（射线确实命中了东西、但那个东西不是可砸目标）时，
	 * {@link #lookedAt} 返回 {@code null}，{@link #lockTarget} 就当成「射线擦过去了」，
	 * 转头用 {@link #frontTarget} 的正前锥兜底 —— 把锥内某只怪认成「看着的目标」，
	 * 射程指示器就被点亮了。
	 *
	 * @param target   准星上那只可砸的生物（{@code null} = 没有）
	 * @param occupied 准星已经压在某个实体上了（哪怕它不是可砸目标）⇒ 不允许再用锥形兜底
	 */
	public record Probe(@Nullable LivingEntity target, boolean occupied) {
		private static final Probe EMPTY = new Probe(null, false);
		private static final Probe BLOCKED = new Probe(null, true);
	}

	/**
	 * 眼睛 → 视线射线：返回「看着的那只生物」，同时告诉调用方准星是不是被别的实体占住了。
	 *
	 * @param range 最远看多少格
	 */
	public static Probe probe(Player player, double range) {
		if (player == null || player.level() == null || player.isSpectator() || range <= 0.0D) {
			return Probe.EMPTY;
		}

		Vec3 eye = player.getEyePosition(1.0F);
		Vec3 look = player.getViewVector(1.0F);
		Vec3 end = eye.add(look.scale(range));

		// 先看方块：准星前面是一堵墙时，墙后面的生物不算「看着」
		BlockHitResult block = player.level().clipIncludingBorder(new ClipContext(eye, end,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		if (block.getType() != HitResult.Type.MISS) {
			end = block.getLocation();
		}

		AABB search = player.getBoundingBox()
				.expandTowards(end.subtract(player.position()))
				.inflate(1.0D);
		// ★ 这里放宽成「射线上的任意实体」（不再只认 LivingEntity）：
		//   只认生物的话，「看着船」和「什么都没看到」在结果上无法区分。
		EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, end, search,
				DiscTargeting::occupiesCrosshair, eye.distanceToSqr(end));
		if (hit == null) {
			return Probe.EMPTY;
		}
		if (hit.getEntity() instanceof LivingEntity living && canTarget(living)
				&& isValidTarget(player, living)) {
			return new Probe(living, false);
		}
		// 打到的是船 / 矿车 / 展示框 / 自己的宠物 / 贴脸的怪 —— 准星被占住了，
		// 玩家在看的就是它，别再拿锥形兜底去认另一只怪。
		return Probe.BLOCKED;
	}

	/**
	 * 兜底：视线 {@link #FRONT_TARGET_DOT}（±10°）锥内<b>最贴准心</b>的、<b>看得见的</b>生物。
	 *
	 * <p>不做细射线 —— 只回答「玩家正对着哪一只」。给 {@link #lookedAt}
	 * 擦过去 / 被实体边界判空的情况兜底，避免飞盘退回去追身边的怪。
	 *
	 * <p>★ 排序口径：<b>角度优先，距离只做并列时的次级键</b>。玩家按「屏幕上离准心多近」
	 * 判断目标，不按「离自己多近」—— 旧版取锥内 3D 距离最近，会让「偏一点但很近」的怪
	 * 抢走「正对准心但更远」的那只（描边落在离准心更远的生物上）。现在改成取
	 * {@code dot(toTarget, look)} 最大（最贴准心）的那只；只有角度几乎相同的两只才比距离。
	 * 这等价于「把精确射线加粗到刚好碰上最贴准心的目标」，又不会擦边误锁到旁边生物。
	 *
	 * <p><b>必须查遮挡</b>（修 BUG：隔着方块看向生物，射程指示器也被点亮）。
	 * 精确射线被墙截断后什么实体都碰不到，这里如果不查方块，锥子里躲在墙后的怪就会被认成
	 * 「看着的目标」—— 玩家眼前明明是一堵墙。所以逐个候选做一次
	 * {@link LivingEntity#hasLineOfSight(Entity)}（眼睛 ↔ 眼睛，COLLIDER 方块），
	 * 墙后 / 山后的直接跳过，取<b>看得见的那只里最贴准心的</b>。
	 *
	 * <p>为什么不用「视线到中心点」的射线：怪只有头部露在掩体后（矮墙、坑里）也是可以砸的，
	 * 眼睛对眼睛这一条正好符合「你看得见它」的直觉，而且原版 AI 也是这么判可见性的。
	 *
	 * @param range 最远多少格
	 * @return 锥内没有合格生物时返回 {@code null}
	 */
	public static @Nullable LivingEntity frontTarget(Player player, double range) {
		if (player == null || player.level() == null || player.isSpectator() || range <= 0.0D) {
			return null;
		}
		Vec3 eye = player.getEyePosition(1.0F);
		Vec3 look = player.getViewVector(1.0F);
		if (look.lengthSqr() < 1.0E-8D) {
			return null;
		}
		look = look.normalize();

		AABB area = player.getBoundingBox().inflate(range);
		LivingEntity best = null;
		double bestDot = -1.0D;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : player.level().getEntities(player, area, DiscTargeting::canTarget)) {
			if (!(candidate instanceof LivingEntity living) || !isValidTarget(player, living)) {
				continue;
			}
			Vec3 toTarget = living.getBoundingBox().getCenter().subtract(eye);
			double distance = toTarget.length();
			if (distance <= MIN_TARGET_DISTANCE || distance > range) {
				continue;
			}
			double dot = toTarget.scale(1.0D / distance).dot(look);
			if (dot < FRONT_TARGET_DOT) {
				continue;
			}
			// ★ 视角优先：dot 越大越贴准心。角度几乎相同（0.1% 以内）时才用距离分胜负。
			//   例：正对准心 16 格的 B（dot≈1）胜过偏左 7 格的 A（dot≈0.985）——
			//   玩家看到的就是 B 贴着准心，锁的也必须是 B。
			boolean better = dot > bestDot + ANGLE_TIE_EPS
					|| (Math.abs(dot - bestDot) <= ANGLE_TIE_EPS && distance < bestDistance);
			// ★ 遮挡判定只对「当前最优候选」做：省体素射线，且墙后的直接跳过继续看下一只。
			if (better && player.hasLineOfSight(living)) {
				bestDot = dot;
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/**
	 * <b>沿一条射线锁定生物</b>（发射器 / 旋风发射器用）。
	 *
	 * <p>玩家投掷时准星锁定走 {@link #lockTarget(Player, double)}；发射器没有玩家，
	 * 它的「准星」就是<b>发射朝向</b> {@code dir}。这里按同一套口径沿这条轴找目标：
	 * 正前 {@link #FRONT_TARGET_DOT} 锥内、距离在 {@code range} 内、最近优先、且视线通畅。
	 *
	 * <p>为什么要这一步：重盘的「爬到目标头顶 → 俯冲」寻路只认
	 * {@code lockedTarget} 或「寻猎已启动后的路径索敌」，两者都拿不到目标时它只会
	 * 按出手仰角平飞。发射器打出去的重盘因此永远不会爬升下砸（玩家报的
	 * 「被发射器发射的重盘没有走特殊飞行方法」）。给它一个沿炮口的锁定，
	 * 行为就和「玩家瞄着怪扔」一致了。
	 *
	 * @param origin 出手点（发射器炮口）
	 * @param dir    发射方向（会自动归一化）
	 * @param range  锁定距离（一般传飞盘这一趟的 {@code reach()}）
	 * @param ignore 需要跳过的实体（飞盘自己）；可为 {@code null}
	 * @return 锥内最近且可见的生物；没有则 {@code null}
	 */
	public static @Nullable LivingEntity lockAlongAxis(ServerLevel level, Vec3 origin, Vec3 dir,
			double range, @Nullable Entity ignore) {
		if (level == null || origin == null || dir == null || range <= 0.0D) {
			return null;
		}
		if (dir.lengthSqr() < 1.0E-8D) {
			return null;
		}
		Vec3 axis = dir.normalize();

		AABB area = new AABB(origin, origin).inflate(range);
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : level.getEntities(ignore, area, DiscTargeting::canTarget)) {
			if (!(candidate instanceof LivingEntity living)) {
				continue;
			}
			if (ignore != null && living == ignore) {
				continue;
			}
			// 贴身的不算：刚出炮口时半径内多半是炮口旁的杂物 / 挡路宠物
			if (living.distanceToSqr(origin.x, origin.y, origin.z)
					<= MIN_TARGET_DISTANCE * MIN_TARGET_DISTANCE) {
				continue;
			}
			Vec3 toTarget = living.getBoundingBox().getCenter().subtract(origin);
			double distance = toTarget.length();
			if (distance <= MIN_TARGET_DISTANCE || distance > range) {
				continue;
			}
			// 必须落在炮口的正前锥里（和玩家准星兜底同一个 10° 口径）
			if (toTarget.scale(1.0D / distance).dot(axis) < FRONT_TARGET_DOT) {
				continue;
			}
			// 只在「比当前最优更近」时才做遮挡射线，省掉大量没必要的体素检测
			if (distance < bestDistance && hasLineOfSight(level, origin, living)) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/**
	 * 从 {@code origin} 到生物中心有没有被方块挡住（只认碰撞箱，与原版视线判定同口径）。
	 *
	 * <p>发射器没有 {@code Player#hasLineOfSight} 可用，所以这里用方块射线自己判。
	 */
	private static boolean hasLineOfSight(ServerLevel level, Vec3 origin, LivingEntity target) {
		Vec3 to = target.getBoundingBox().getCenter();
		BlockHitResult hit = level.clip(new ClipContext(origin, to,
				ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, target));
		return hit.getType() == HitResult.Type.MISS;
	}

	/** 精确射线 → 正前锥兜底的组合判定（服务端锁定与 HUD 都用它，保证一致）。 */
	public static @Nullable LivingEntity lockTarget(Player player, double range) {
		Probe probe = probe(player, range);
		if (probe.target() != null) {
			return probe.target();
		}
		// ★ 修 BUG（看着船 / 展示框 / 自己的宠物，射程指示器却被点亮）：
		//   准星已经压在某个实体上 ⇒ 玩家在看它，这里直接返回 null，
		//   不再用正前锥兜底去认锥内另一只怪。锥形兜底只服务于「射线真的什么都没碰到」
		//   （远处生物只有几像素宽、帧间插值让射线从它旁边擦过去）这一种情况。
		if (probe.occupied()) {
			return null;
		}
		return frontTarget(player, range);
	}

	/**
	 * <b>投掷 / 指示器共用的「寻猎锁定」口径</b>。
	 *
	 * <p>先按原来的 {@link #hittableTarget} 判（准星真的指着一只、且在射程内）；
	 * 没瞄到生物时，取准星打到的空地（射线没打方块就取视线末端 {@code reach} 处），
	 * 在它周围 <b>n 格</b>内找一只可攻击、看得见的生物 —— 这就是「看着旁边的空地，
	 * 附近的怪也让指示器亮起并描边」的口径。
	 *
	 * <p>投掷时把手结果交给飞盘的 {@code lockedTarget}，飞行转向只追这一只；
	 * 指示器每刻也用同一个函数，所以「HUD 亮的」和「飞盘会追的」永远一致。
	 *
	 * @param huntingLevel 寻猎等级 n；{@code <= 0} 时不扩范围
	 */
	public static @Nullable LivingEntity huntingTarget(Player player, double reach, int huntingLevel) {
		LivingEntity direct = hittableTarget(player, reach);
		if (direct != null || huntingLevel <= 0 || player == null || player.level() == null) {
			return direct;
		}
		Vec3 aim = aimedBlock(player, reach);
		if (aim == null) {
			Vec3 eye = player.getEyePosition(1.0F);
			aim = eye.add(player.getViewVector(1.0F).scale(reach));
		}
		double radius = huntingLevel;
		AABB area = new AABB(aim, aim).inflate(radius);
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Entity candidate : player.level().getEntities(player, area, DiscTargeting::canTarget)) {
			if (!(candidate instanceof LivingEntity living) || living == player) {
				continue;
			}
			if (living.isAlliedTo(player)
					|| (living instanceof OwnableEntity ownable && ownable.getOwner() == player)) {
				continue;
			}
			Vec3 center = living.getBoundingBox().getCenter();
			double distance = center.distanceTo(aim);
			if (distance > radius || distance < MIN_TARGET_DISTANCE) {
				continue;
			}
			if (!player.hasLineOfSight(living)) {
				continue;
			}
			if (distance < bestDistance) {
				bestDistance = distance;
				best = living;
			}
		}
		return best;
	}

	/**
	 * <b>「对我索敌」：找正以 {@code owner} 为攻击目标的生物</b>（玩家要求）。
	 *
	 * <p>判定口径 = {@code mob.getTarget() == owner}（原版仇恨目标），只认活着的、射程内的、
	 * 且不是主人自己的驯服宠物 / 同队盟友 —— 取最近的一只。
	 * 环绕飞盘的「索敌方式=对我索敌」与叼盘狼的同名判定共用这一套。
	 *
	 * @return 没有生物正盯着主人时返回 {@code null}
	 */
	public static @Nullable LivingEntity targetingOwner(Player owner, double radius) {
		if (!(owner.level() instanceof ServerLevel level)) {
			return null;
		}
		AABB box = owner.getBoundingBox().inflate(radius);
		LivingEntity best = null;
		double bestDistance = Double.MAX_VALUE;
		for (Mob mob : level.getEntitiesOfClass(Mob.class, box,
				candidate -> candidate.getTarget() == owner && candidate.isAlive() && !candidate.isRemoved())) {
			if (mob.isAlliedTo(owner) || (mob instanceof OwnableEntity ownable && ownable.getOwner() == owner)) {
				continue;
			}
			double distance = owner.distanceToSqr(mob);
			if (distance < bestDistance) {
				bestDistance = distance;
				best = mob;
			}
		}
		return best;
	}

	/**
	 * 「指示器被填充」的判定：准星指着一只在射程内的可击中生物。
	 *
	 * <p>射程指示器的满盘图标、以及幽匿飞盘满条时的音波释放，都走这同一个方法 ——
	 * 保证「看到指示器满了 ⇒ 右键一定是音波」所见即所得，不会出现指示器亮着却打不中、
	 * 或指示器空着却放了音波的情况。
	 *
	 * <p>探测射线刻意用 {@link #PROBE_RANGE}（80 格）而非真实射程：先找到「看着的那只」，
	 * 再单独比距离，这样「看着但太远」才会得到 {@code null}（空盘 / 普通攻击）。
	 *
	 * <p><b>★ 距离口径必须和 {@link #lockTarget} / {@link #frontTarget} 完全一致</b>：
	 * 服务端索敌用的是「眼睛 → 目标包围盒中心」，旧代码这里却用 {@code player.distanceTo(target)}
	 * （脚底 → 脚底）。高低差、高个生物上两者能差好几格，于是玩家看到空盘，
	 * 服务端却认为仍在射程内 —— 末影盘又是隔空直接结算（不飞过去），
	 * 就变成「指示器明明空着，还是打到了所视生物」。现在统一用眼到中心的距离。
	 *
	 * @param reach 手里这枚飞盘的实际射程（{@code ThrowingDiscEntity.reachRange}）
	 * @return 可以击中时返回那只生物；没瞄人 / 太远 / 隔着方块时为 {@code null}
	 */
	public static @Nullable LivingEntity hittableTarget(Player player, double reach) {
		LivingEntity target = lockTarget(player, Math.max(PROBE_RANGE, reach));
		if (target == null) {
			return null;
		}
		Vec3 eye = player.getEyePosition(1.0F);
		if (eye.distanceTo(target.getBoundingBox().getCenter()) > reach) {
			return null;
		}
		return target;
	}

	/**
	 * 只认「活着、可被选中、不是旁观者」的生物。飞盘自己（投掷物）不算。
	 *
	 * <p><b>盔甲架不算</b>：它在代码里确实是 {@link LivingEntity}，但不是生物 ——
	 * 以前准星对着盔甲架，射程指示器会亮成「可击中」，飞盘还会去追它。
	 * 碰撞命中照旧（飞盘撞上去仍然能打碎它），只是不再被当作<b>锁定目标</b>。
	 */
	private static boolean canTarget(Entity entity) {
		return entity instanceof LivingEntity living
				&& !(living instanceof ArmorStand)
				// ★ 防误伤开关：开启时已驯服生物（原版宠物）不进入寻猎候选。
				&& !sparesTamed(living)
				&& living.isAlive()
				&& !living.isRemoved()
				&& living.isPickable()
				&& !living.isSpectator();
	}

	/**
	 * 防误伤开（默认）时，已驯服生物不进入寻猎候选 —— 既不锁定、也不出白色描边。
	 * <p>副本无金小麦/金鞍体系，已驯服生物按原版 {@link OwnableEntity} 判定。
	 */
	private static boolean sparesTamed(LivingEntity living) {
		return full_funny.FullFunnyConfig.friendlyFireProtection()
				&& living instanceof OwnableEntity ownable && ownable.getOwner() != null;
	}

	/**
	 * 准星是否被这个实体「占住」—— 用来区分「射线打空的」和「射线打在了别的东西上」。
	 *
	 * <p>要排除掉三类「飘在眼前但不是被瞄准的东西」，否则它们会把射程提示白白熄掉：
	 * <ul>
	 *   <li>{@link Projectile} —— 飞行中的箭 / 火球，以及<b>回程中的飞盘自己</b>；</li>
	 *   <li>{@link ItemEntity} —— 地上 / 空中的掉落物；</li>
	 *   <li>{@link ExperienceOrb} —— 经验球。</li>
	 * </ul>
	 * 剩下的（船、矿车、展示框、盔甲架、生物……）都算占住准星。
	 */
	private static boolean occupiesCrosshair(Entity entity) {
		if (!entity.isPickable() || !entity.isAlive() || entity.isSpectator()) {
			return false;
		}
		return !(entity instanceof Projectile)
				&& !(entity instanceof ItemEntity)
				&& !(entity instanceof ExperienceOrb);
	}

	/** 再排除「贴身挡路的」和「自己人」：它们不该抢走锁定。 */
	private static boolean isValidTarget(Player player, LivingEntity living) {
		if (living == player || living.isSpectator()) {
			return false;
		}
		// 贴身：宠物跟着玩家走、怪被推挤到脸上，都会被细射线先命中
		if (player.distanceToSqr(living) <= MIN_TARGET_DISTANCE * MIN_TARGET_DISTANCE) {
			return false;
		}
		// 自己人：驯服宠物 / 同队
		// 自己人（驯服宠物）这一档同样受防误伤开关控制。
		if (living instanceof OwnableEntity ownable && ownable.getOwner() == player
				&& full_funny.FullFunnyConfig.friendlyFireProtection()) {
			return false;
		}
		return !player.isAlliedTo(living);
	}
}
