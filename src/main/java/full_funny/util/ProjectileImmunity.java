package full_funny.util;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.wither.WitherBoss;

/**
 * 判断一个生物是不是「对弹射物免疫」。
 *
 * <p>玩家要求：所有飞盘都不能攻击「弹射物免疫」的生物 ——
 * 最典型的例子是<b>二阶段凋零</b>（{@code isPowered()} 为真时，
 * 原版 {@code WitherBoss#hurtServer} 会直接拒绝 {@code AbstractArrow} 与 {@code WindCharge}）。
 *
 * <p>为什么不用 tag：26.1.2 的 {@code DamageTypeTags} 里<b>没有</b>
 * 「弹射物免疫」这一类标记（有 {@code IS_PROJECTILE} 表示「这是弹射物伤害」，
 * 但没有「谁免疫它」）。所以只能按生物自己的行为判断。
 *
 * <p>判定顺序（任一命中即认为免疫）：
 * <ol>
 *   <li><b>凋零二阶段</b>：{@code WitherBoss#isPowered()}（原版的箭 / 风弹免疫）；</li>
 *   <li><b>通用探测</b>：用弹射物伤害源询问目标的 {@code isInvulnerableTo}，
 *       覆盖其它模组生物自定义的弹射物免疫。</li>
 * </ol>
 *
 * <p>注意：不能把飞盘自己的伤害源拿去问 —— 我们的伤害类型是 {@code thrown}，
 * 目标免疫的是「箭」，两者不是一回事；必须用真正的弹射物伤害源探测。
 */
public final class ProjectileImmunity {

	/** 探测用的弹射物伤害类型（原版箭）。 */
	private static final net.minecraft.resources.ResourceKey<net.minecraft.world.damagesource.DamageType> PROBE_TYPE =
			DamageTypes.ARROW;

	private ProjectileImmunity() {
	}

	/**
	 * 这个生物是否「对弹射物免疫」。
	 *
	 * @param level  服务端世界（用于取伤害源注册表）
	 * @param target 待判定的生物
	 * @return 免疫 ⇒ {@code true}（调用方应拒绝对它出手）
	 */
	public static boolean isImmune(ServerLevel level, LivingEntity target) {
		if (level == null || target == null) {
			return false;
		}

		// 1. 凋零二阶段：原版明确免疫箭与风弹。
		if (target instanceof WitherBoss wither && wither.isPowered()) {
			return true;
		}

		// 2. 通用探测：拿「箭」这种弹射物伤害去问它免不免疫。
		//    无实体的伤害源即可，不会触发任何副作用。
		try {
			DamageSource probe = new DamageSource(
					level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DAMAGE_TYPE)
							.getOrThrow(PROBE_TYPE));
			if (probe.is(DamageTypeTags.IS_PROJECTILE) && target.isInvulnerableTo(level, probe)) {
				return true;
			}
		} catch (RuntimeException ignored) {
			// 注册表缺失等异常：保守地认为不免疫，不影响正常战斗。
		}

		return false;
	}

}
