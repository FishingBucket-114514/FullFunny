package full_funny.entity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.wolf.Wolf;

/**
 * <b>狼之间的目标共享</b>（玩家要求：「一只狗与生物拉扯时，其他狗会跟上去帮忙」）。
 *
 * <p>一只狗按「玩家指定 / 玩家攻击过 / 攻击玩家」三类选到目标后，把它登记进这里；
 * 附近的狗（叼盘的接手一起远程拉扯，没叼盘的用原版近战扑上去）都会查这张表。
 * 因为第一只狗的目标本来就已经过那三类过滤，帮忙的狗不会因此去打不该打的东西。
 *
 * <p>共享是<b>有时限</b>的（{@link #SHARE_TICKS}），而且叼盘狗在 goal 运行期间每刻
 * {@link #share(Wolf, LivingEntity, long)} 续期 —— 否则拉扯超过 5 秒后记录过期，
 * 队友就"看不见"目标了。表本身很小（同时被围攻的目标通常只有一两个）。
 *
 * <p><b>一个目标允许多只狗同时登记</b>：以前是 {@code Map<目标, 单个狼>}，第二只狗加入时
 * 会覆盖第一只，导致第一只反而被 {@code findNearbyTarget} 当成"自己登记的"跳过。
 * 现在是 {@code Map<目标, Map<狼, 过期时刻>>}。
 */
public final class WolfDiscTargetShare {

	/** 一条目标记录的存活时间（刻）。 */
	private static final long SHARE_TICKS = 100L;

	/** 目标 UUID → (正在打它的狼 UUID → 这条登记的过期时刻)。 */
	private static final Map<UUID, Map<UUID, Long>> SHARED = new HashMap<>();

	private WolfDiscTargetShare() {
	}

	/** 登记「这条狼正在打这个目标」，顺带刷新时限（每刻调用即可保持有效）。 */
	public static void share(Wolf wolf, LivingEntity target, long gameTime) {
		SHARED.computeIfAbsent(target.getUUID(), key -> new HashMap<>())
				.put(wolf.getUUID(), gameTime + SHARE_TICKS);
	}

	/**
	 * 找附近<b>别的</b>狗正在打的目标，取最近的一只。
	 *
	 * @return 没有可用共享目标时返回 {@code null}
	 */
	public static @Nullable LivingEntity findNearbyTarget(Wolf self, double radius, long gameTime) {
		if (!(self.level() instanceof ServerLevel level)) {
			return null;
		}
		// 顺手清掉过期的（狗死了、目标换了、战斗结束）。
		SHARED.values().removeIf(wolves -> {
			wolves.values().removeIf(expireAt -> expireAt <= gameTime);
			return wolves.isEmpty();
		});

		LivingEntity best = null;
		double bestDistanceSqr = Double.MAX_VALUE;
		for (Map.Entry<UUID, Map<UUID, Long>> entry : SHARED.entrySet()) {
			Map<UUID, Long> wolves = entry.getValue();
			// 只有自己一只狗登记 ⇒ 不算「队友帮忙」；有别的狗登记即可（哪怕自己也在打）。
			boolean othersToo = wolves.size() > 1 || !wolves.containsKey(self.getUUID());
			if (!othersToo) {
				continue;
			}
			Entity entity = level.getEntity(entry.getKey());
			if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isRemoved()) {
				continue;
			}
			double distanceSqr = self.distanceToSqr(living);
			if (distanceSqr <= radius * radius && distanceSqr < bestDistanceSqr) {
				bestDistanceSqr = distanceSqr;
				best = living;
			}
		}
		return best;
	}

	/** 目标被取消 / 死亡时主动撤掉登记（不是必须，但能让队友立刻停手）。 */
	public static void clear(LivingEntity target) {
		SHARED.remove(target.getUUID());
	}

	/** 这条狼不再打任何目标（死亡 / 停手）时清掉它的全部登记。 */
	public static void clear(Wolf wolf) {
		UUID wolfId = wolf.getUUID();
		SHARED.values().forEach(wolves -> wolves.remove(wolfId));
		SHARED.values().removeIf(Map::isEmpty);
	}
}
