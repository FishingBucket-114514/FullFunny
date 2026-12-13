package full_funny.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.ItemStack;

import full_funny.FullFunnyConfig;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.potion.PotionDiscData;

/**
 * <b>叼着药水飞盘的狗，每刻读取飞盘上的药水条目并给自己挂效果</b>（玩家要求）。
 *
 * <h2>规则</h2>
 * <ul>
 *   <li>狗嘴里（主手槽，见 {@link WolfDiscCarry#discInMouth}）叼着带
 *       {@code POTION_DISC} 的飞盘时，<b>每游戏刻</b>把<b>所有条目</b>的<b>所有效果</b>
 *       各挂一次，<b>时长固定 20 刻</b>（1 秒）—— 每刻续一次，等于「叼着就一直有」；</li>
 *   <li><b>瞬间效果</b>（瞬间治疗 / 瞬间伤害等）不能每刻触发，改为按配置
 *       {@code throwing_disc.wolf_potion_instant_cooldown} 的冷却触发，
 *       默认 150 刻 = 7.5 秒，可填 0（每刻都触发）到 1000000；</li>
 *   <li><b>不消耗</b>飞盘上的药水残留量 —— 狗只是「读取」，残余量只在扔出去命中 / 环绕体命中时扣。</li>
 * </ul>
 *
 * <p>冷却按「这条狗 + 这个效果」分别计时，所以一枚盘同时带瞬间治疗与瞬间伤害时，
 * 两者各走各的冷却，不会互相抢占（例如治愈与伤害交替的药水盘）。
 */
public final class WolfDiscPotion {

	/** 每刻续期的时长（刻）。玩家要求固定 20 刻。 */
	private static final int BUFF_TICKS = 20;

	/**
	 * 每条狗 → (效果 → 下次可以触发的游戏刻)。
	 *
	 * <p>只在「狗嘴里的盘已经没了 / 条目耗尽」时整条清掉，所以不会随着时间无限增长
	 * —— 狗一旦不再叼盘就走 {@link #forget(UUID)}。
	 */
	private static final Map<UUID, Map<MobEffect, Long>> INSTANT_READY = new HashMap<>();

	private WolfDiscPotion() {
	}

	/** 每刻调用一次（{@code WolfDiscEvents#onWolfTick}）。 */
	public static void tick(Wolf wolf) {
		if (!(wolf.level() instanceof ServerLevel level) || wolf.isRemoved() || !wolf.isAlive()) {
			return;
		}
		ItemStack stack = WolfDiscCarry.discInMouth(wolf);
		PotionDiscData data = stack.isEmpty()
				? null
				: stack.get(FullFunnyModDataComponents.POTION_DISC.get());
		if (data == null || !data.hasUsable()) {
			forget(wolf.getUUID());
			return;
		}
		long now = level.getGameTime();
		for (PotionDiscData.Entry entry : data.entries()) {
			if (entry.charges() <= 0 || entry.pending()) {
				continue;
			}
			for (MobEffectInstance effect : entry.potion().getAllEffects()) {
				MobEffect type = effect.getEffect().value();
				if (type.isInstantenous()) {
					if (instantReady(wolf, type, now)) {
						// 原版口径：source / owner / target 都是这条狗本身。
						type.applyInstantenousEffect(level, wolf, wolf, wolf,
								effect.getAmplifier(), 1.0D);
					}
					continue;
				}
				// 非瞬间效果：每刻续成 20 刻，视觉 / 环境参数沿用药水里的设置。
				wolf.addEffect(new MobEffectInstance(effect.getEffect(), BUFF_TICKS,
						effect.getAmplifier(), effect.isAmbient(), effect.isVisible()));
			}
		}
	}

	/** 这条狗此刻能不能触发这个瞬间效果；能的话顺手记下这次的冷却。 */
	private static boolean instantReady(Wolf wolf, MobEffect type, long now) {
		Map<MobEffect, Long> byEffect =
				INSTANT_READY.computeIfAbsent(wolf.getUUID(), ignored -> new HashMap<>());
		Long until = byEffect.get(type);
		if (until != null && now < until) {
			return false;
		}
		byEffect.put(type, now + Math.max(0, FullFunnyConfig.wolfPotionInstantCooldownTicks()));
		return true;
	}

	/** 狗不再叼药水盘（或条目耗尽）时清掉它的冷却表。 */
	private static void forget(UUID wolfId) {
		INSTANT_READY.remove(wolfId);
	}
}
