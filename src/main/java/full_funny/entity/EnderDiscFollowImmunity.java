package full_funny.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import full_funny.FullFunnyMod;
import full_funny.util.EnderDiscTraits;

/**
 * <b>末影飞盘跟随形态：给主人「一次性免疫弹射物攻击」。</b>
 *
 * <p>玩家要求：末影飞盘跟随玩家时，玩家每 5 / 4 / 3 秒（忠诚 I / II / III+）获得
 * <b>一次</b>弹射物伤害免疫。用掉后进入冷却，冷却结束且仍有末影盘跟随则自动重新充能。
 *
 * <p>实现要点：
 * <ul>
 *   <li>只挡<b>弹射物</b>伤害源（{@link DamageTypeTags#IS_PROJECTILE}），近战 / 爆炸照常；</li>
 *   <li>用 {@link LivingIncomingDamageEvent}（伤害写入生命值之前），取消后连击退 / 仇恨都不发生；</li>
 *   <li>充能 / 冷却状态写在玩家 persistent data（见 {@link EnderDiscTraits}），跨存档保留；</li>
 *   <li>每 tick 检查重新充能（{@link PlayerTickEvent.Post}），跟随物没了就清掉充能。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class EnderDiscFollowImmunity {

	private EnderDiscFollowImmunity() {
	}

	@SubscribeEvent
	public static void onIncomingDamage(LivingIncomingDamageEvent event) {
		if (!(event.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		// 只挡弹射物伤害
		if (!event.getSource().is(DamageTypeTags.IS_PROJECTILE)) {
			return;
		}
		if (!EnderDiscTraits.isCharged(player)) {
			return;
		}
		int loyalty = EnderDiscTraits.maxLoyaltyOfFollowing(player);
		if (EnderDiscTraits.consume(player, loyalty)) {
			event.setCanceled(true);
			FullFunnyMod.LOGGER.debug("[ender-disc] projectile immunity consumed: player={} loyalty={}",
					player.getName().getString(), loyalty);
		}
	}

	@SubscribeEvent
	public static void onPlayerTick(PlayerTickEvent.Post event) {
		if (!(event.getEntity() instanceof ServerPlayer player)) {
			return;
		}
		EnderDiscTraits.tickRecharge(player);
	}
}
