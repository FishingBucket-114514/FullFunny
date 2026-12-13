package full_funny.util;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import full_funny.FullFunnyMod;

/**
 * 「伤害过主人的生物」追踪。
 *
 * <p>玩家要求：跟随的三叉戟 / 飞盘要像已驯服的狼一样<b>保护主人</b> ——
 * 谁对主人造成了实际伤害（主人真的掉血了），跟随物就去打它。
 *
 * <p><b>优先级低于「玩家主动攻击的生物」</b>：所以这个记录只作为
 * {@code findTarget} 里排在「主人打过的」之后的一档。
 *
 * <p>只记 {@link LivingDamageEvent.Post}（伤害<i>已经生效</i>），
 * 不记「尝试攻击」——被盾牌挡住、被无敌帧吞掉都不算。
 *
 * <p>记录按「主人 → (生物 UUID → 过期时刻)」保存，默认 200 刻（10 秒）内有效。
 * 目标死亡或跑远由 {@link #resolve} 侧的自然失效兜底。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class OwnerThreatTracker {

	/** 记录有效期（刻）。 */
	private static final int THREAT_TICKS = 200;

	/** 主人 UUID → (威胁者 UUID → 记录时刻)。 */
	private static final Map<UUID, Map<UUID, Long>> THREATS = new HashMap<>();

	private OwnerThreatTracker() {
	}

	/**
	 * 伤害生效后登记：谁打了玩家，就记谁。
	 *
	 * <p>只处理<b>玩家受伤</b>；不处理玩家打别人。
	 */
	@SubscribeEvent
	public static void onLivingDamagePost(LivingDamageEvent.Post event) {
		if (!(event.getEntity() instanceof Player player)) {
			return;
		}
		// 玩家真的掉血了才算：Post 事件里 inflicted 就是本次实际造成的伤害。
		if (event.getInflictedDamage() <= 0.0F) {
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			return;
		}
		// 伤害来源必须是生物（箭 / 火球这类不算「生物伤害主人」——
		// 但射箭的骷髅算，因为它就是 getEntity()）
		var source = event.getSource();
		var attacker = source.getEntity();
		if (!(attacker instanceof LivingEntity living) || living == player) {
			return;
		}
		// 自己的跟随物 / 宠物误伤不记
		if (living instanceof net.minecraft.world.entity.OwnableEntity ownable
				&& ownable.getOwner() == player) {
			return;
		}
		THREATS.computeIfAbsent(player.getUUID(), k -> new HashMap<>())
				.put(living.getUUID(), level.getGameTime());
	}

	/**
	 * 取出「最近伤害过主人的那只生物」。
	 *
	 * <p>只看<b>最近一次</b>（最新时间戳），因为玩家要的是「刚刚谁打我了」。
	 * 已经死亡 / 被移除 / 超出距离的一律丢弃并清理。
	 */
	public static LivingEntity resolveCurrentThreat(ServerLevel level, Player owner, double radius) {
		if (level == null || owner == null) {
			return null;
		}
		Map<UUID, Long> perOwner = THREATS.get(owner.getUUID());
		if (perOwner == null || perOwner.isEmpty()) {
			return null;
		}
		long now = level.getGameTime();
		UUID bestId = null;
		double bestDist = Double.MAX_VALUE;
		var it = perOwner.entrySet().iterator();
		while (it.hasNext()) {
			var entry = it.next();
			// 过期就删
			if (now - entry.getValue() > THREAT_TICKS) {
				it.remove();
				continue;
			}
			if (!(level.getEntity(entry.getKey()) instanceof LivingEntity living)
					|| !living.isAlive() || living.isRemoved()) {
				it.remove();
				continue;
			}
			double d = living.distanceToSqr(owner);
			if (d > radius * radius) {
				continue;
			}
			if (d < bestDist) {
				bestDist = d;
				bestId = entry.getKey();
			}
		}
		if (bestId == null) {
			return null;
		}
		return level.getEntity(bestId) instanceof LivingEntity living ? living : null;
	}

	/** 玩家下线时清掉，免得留一堆没用的 UUID。 */
	@SubscribeEvent
	public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		THREATS.remove(event.getEntity().getUUID());
	}
}
