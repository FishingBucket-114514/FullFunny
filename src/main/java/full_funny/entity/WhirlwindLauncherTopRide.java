package full_funny.entity;

import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

import full_funny.FullFunnyMod;

/**
 * <b>★ 本轮新增：站在旋风发射器头顶的生物「暂时无视摔落伤害」。</b>
 *
 * <p>玩家原话：「站在旋风发射器头顶的生物暂时无视摔落伤害」。
 * 这一条与「弹射时会朝着玩家视角的 XZ 方向位移（带着站在它头上的生物）」是配套的：
 * 朝下发射风弹 ⇒ 发射器做一次五格大跳 ⇒ 顶上的生物被 {@code carryStandingEntities}
 * 一起带上去再落下来，落地那一下当然不该摔伤。
 *
 * <h3>为什么用 {@link LivingFallEvent} 而不是「每刻把 {@code fallDistance} 清零」</h3>
 * 清零 {@code fallDistance} 只能影响「之后」的伤害：实体落地那一瞬的伤害是
 * {@code Entity#checkFallDamage → Block#fallOn → causeFallDamage} 在<b>同一个 tick 里</b>
 * 算完的，清零与它谁先谁后取决于实体 tick 顺序（发射器 id 比玩家小时，玩家先 tick ⇒
 * 伤害已经结算，再清零也没用）。而 {@link LivingFallEvent} 就在
 * {@code LivingEntity#causeFallDamage} 里、真正的伤害数字被算出来之前，取消它就是
 * 「这一次摔落伤害不存在」——与 {@code WhirlwindLauncherEntity#causeFallDamage} 对
 * <b>它自己</b>的那条覆盖是同一个口径。
 *
 * <h3>★ 本单：发射自己 ⇒ 免疫下一次摔伤</h3>
 * <p>玩家原话：「发射自己后免疫下一次摔伤，下落高度大于 0 且不是被攻击」。
 * 标记 {@link WhirlwindLauncherFiring#LAUNCH_FALL_IMMUNITY_KEY} 由
 * {@code fireCapturedPlayer} 在发射那一刻写在玩家身上，这里消费：
 * <ul>
 *   <li>落地时读到标记 ⇒ 取消这一次摔落伤害并清掉标记（下落高度 ≤ 0 时本来也无伤）；</li>
 *   <li>途中被<b>攻击</b>（任何非摔落来源的伤害）⇒ 标记直接作废，落地按正常规则结算 ——
 *       见 {@link #onIncomingDamage}。</li>
 * </ul>
 *
 * <h3>两条判据（任一成立就取消）</h3>
 * <ol>
 *   <li><b>此刻正站在某台发射器顶面上</b>（{@link WhirlwindLauncherEntity#isEntityStandingOnTop}）——
 *       覆盖「站在上面不动」「刚落到它顶上」这些情况；</li>
 *   <li><b>刚刚被它带着走过</b>（{@code PersistentData} 里的
 *       {@link WhirlwindLauncherEntity#RIDE_FALL_IMMUNITY_KEY} 时间戳还没过期）——
 *       覆盖「落地那一刻人已经被甩到旁边 / 脚下已经不是顶面」的时序。
 *       时间戳由 {@code carryStandingEntities} 在服务端每刻刷新，
 *       宽限 {@link WhirlwindLauncherEntity#RIDE_FALL_IMMUNITY_TICKS} = 3 秒。</li>
 * </ol>
 * 两条都是<b>暂时</b>的：走下顶面 / 窗口过期之后，普通摔落伤害照旧。
 *
 * <p>豁免范围跟顶面一致：由 {@code carryable_creatures} 决定具体生物，
 * 并由 {@code carrier_condition} 决定哪些发射器（绑定 / 未绑定）能承载；
 * 不在允许范围内的实体站不上顶面，也就不会获得这条豁免。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherTopRide {

	/** 搜索「脚下那台发射器」时给实体碰撞箱加的水平余量（格）：与站立判据的 0.15 余量同量级。 */
	private static final double SEARCH_INFLATE_XZ = 0.6D;

	/** 竖直余量（格）：要能摸到「站在顶面上 / 刚掉下来一点点」这两档。 */
	private static final double SEARCH_INFLATE_Y = 1.5D;

	private WhirlwindLauncherTopRide() {
	}

	@SubscribeEvent
	public static void onLivingFall(LivingFallEvent event) {
		LivingEntity entity = event.getEntity();
		if (entity.isSpectator()) {
			return;
		}
		// ★ 本单：刚刚「把自己发射出去」的玩家 ⇒ 免疫这一次摔伤。
		//   标记一次性消费：不管这一下摔得深不深都不会留到下一次。
		// 26.1.2：CompoundTag#getBoolean 改为返回 Optional<Boolean>，改用带默认值的重载
		if (entity.getPersistentData().getBooleanOr(WhirlwindLauncherFiring.LAUNCH_FALL_IMMUNITY_KEY, false)) {
			entity.getPersistentData().remove(WhirlwindLauncherFiring.LAUNCH_FALL_IMMUNITY_KEY);
			// 只有「真的从高处摔下来」（下落高度 > 0）才谈得上豁免；
			// 高度 ≤ 0 时原版本来就不会造成伤害，这里同样什么都不做。
			if (event.getDistance() > 0.0F) {
				event.setCanceled(true);
			}
			return;
		}
		// ★ 承载模式只在「此刻站在哪台发射器上」时按该发射器的主人判断。
		//   「刚刚被带着走过」的时间戳本身只会在通过承载判定后写入，所以有它就直接免伤。
		// ① 「刚刚被发射器带着走过」的宽限窗口（服务端写入；客户端读不到同步数据也没关系，
		//    客户端那份只影响本地落地音效/粒子，真正的伤害判定在服务端）。
		long immunityUntil = entity.getPersistentData()
				.getLongOr(WhirlwindLauncherEntity.RIDE_FALL_IMMUNITY_KEY, 0L);
		if (immunityUntil > entity.level().getGameTime()) {
			// 只免疫这一次：消费掉时间戳，避免 3 秒窗口内连续多次摔落都被取消。
			entity.getPersistentData().remove(WhirlwindLauncherEntity.RIDE_FALL_IMMUNITY_KEY);
			event.setCanceled(true);
			return;
		}
		// ② 此刻就站在某台发射器的顶面上。
		if (isStandingOnLauncher(entity)) {
			event.setCanceled(true);
		}
	}

	/**
	 * <b>★ 本单：「发射自己」的免摔标记会被一次攻击作废。</b>
	 *
	 * <p>玩家原话的条件是「下落高度大于 0 <b>且不是被攻击</b>」：飞行途中挨了一下，
	 * 就说明这一发被打断了，落地该摔多少就摔多少。所以只要吃到<b>非摔落来源</b>的伤害，
	 * 就把标记清掉（摔伤本身走 {@link LivingFallEvent}，不在这里参与）。
	 */
	@SubscribeEvent
	public static void onIncomingDamage(LivingIncomingDamageEvent event) {
		if (!(event.getEntity() instanceof Player player)) {
			return;
		}
		if (event.getSource().is(DamageTypeTags.IS_FALL)) {
			return;
		}
		if (player.getPersistentData().getBooleanOr(WhirlwindLauncherFiring.LAUNCH_FALL_IMMUNITY_KEY, false)) {
			player.getPersistentData().remove(WhirlwindLauncherFiring.LAUNCH_FALL_IMMUNITY_KEY);
		}
	}

	/** {@code entity} 此刻是不是站在<b>任意一台允许承载它</b>的发射器顶面上。 */
	private static boolean isStandingOnLauncher(LivingEntity entity) {
		AABB search = entity.getBoundingBox()
				.inflate(SEARCH_INFLATE_XZ, SEARCH_INFLATE_Y, SEARCH_INFLATE_XZ);
		for (WhirlwindLauncherEntity launcher : entity.level()
				.getEntitiesOfClass(WhirlwindLauncherEntity.class, search)) {
			if (launcher.isEntityStandingOnTop(entity)
					&& full_funny.FullFunnyConfig.isCarryable(entity, launcher.getOwnerUUID(), launcher.isBound())) {
				return true;
			}
		}
		return false;
	}
}
