package full_funny.entity;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

import full_funny.FullFunnyMod;

/**
 * <b>朝上发射的生物：免疫下一次伤害</b>（玩家第 19 轮要求）。
 *
 * <p>被发射器当作弹药射出去的生物，在 {@link WhirlwindLauncherFiring#spawnUpwardAmmo} 里
 * 打上持久标记 {@link WhirlwindLauncherFiring#NEXT_DAMAGE_IMMUNITY_KEY}；
 * 这里在它第一次受到伤害时取消那次伤害并清除标记 —— 只挡一次，第二次开始正常结算。
 *
 * <p>为什么用 {@link LivingIncomingDamageEvent} 而不是 {@code LivingDamageEvent}：
 * 前者在伤害真正写进生命值之前触发，取消后连击退 / 着火 / 仇恨都不会发生；
 * 后者已经结算了一部分。标记用持久数据（{@code getPersistentData()}）保存，
 * 所以即使生物被区块卸载再加载，这一次免疫仍然有效。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WhirlwindLauncherCreatureImmunity {

	private WhirlwindLauncherCreatureImmunity() {
	}

	@SubscribeEvent
	public static void onIncomingDamage(LivingIncomingDamageEvent event) {
		var data = event.getEntity().getPersistentData();
		// 26.1.2：CompoundTag#getBoolean 改为返回 Optional<Boolean>，这里用带默认值的重载（语义不变）
		if (!data.getBooleanOr(WhirlwindLauncherFiring.NEXT_DAMAGE_IMMUNITY_KEY, false)) {
			return;
		}
		data.remove(WhirlwindLauncherFiring.NEXT_DAMAGE_IMMUNITY_KEY);
		event.setCanceled(true);
		FullFunnyMod.LOGGER.info(
				"[whirlwind_launcher] creature immunity consumed: entity={} type={} damage={}",
				event.getEntity().getId(), event.getEntity().getType().toShortString(), event.getAmount());
	}
}
