package full_funny.util;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import full_funny.init.FullFunnyModItems;

/**
 * <b>末影飞盘的共用口径与跟随免疫状态。</b>
 *
 * <p>玩家要求：
 * <ul>
 *   <li>末影飞盘<b>可以伤害末影人等弹射物免疫生物</b>（其它飞盘按原版弹射物口径分流）；</li>
 *   <li>跟随形态给主人<b>一次性免疫弹射物攻击</b>，用掉后进入冷却，
 *       按忠诚等级 5 / 4 / 3 秒（最低 3 秒）。</li>
 * </ul>
 *
 * <p>免疫状态写在使用者 {@code persistent data} 上，跨存档 / 重进保留；
 * 冷却按游戏 tick 记，纯服务端判定，不发包。
 */
public final class EnderDiscTraits {

	/** 玩家 persistent data 键：末影飞盘跟随免疫的就绪时刻（gameTime）。 */
	private static final String KEY_READY_AT = "full_funny_ender_disc_immune_ready_at";
	/** 玩家 persistent data 键：当前这一次免疫是否还在（尚未被用掉）。 */
	private static final String KEY_CHARGED = "full_funny_ender_disc_immune_charged";

	private EnderDiscTraits() {
	}

	/** 这件物品是不是末影飞盘本体。 */
	public static boolean isEnderDisc(ItemStack stack) {
		return stack != null && !stack.isEmpty()
				&& stack.getItem() == FullFunnyModItems.ENDER_THROWING_DISC.get();
	}

	/**
	 * 当前跟随的末影飞盘里最高的忠诚等级（没有则返回 0），用于算免疫冷却。
	 */
	public static int maxLoyaltyOfFollowing(ServerPlayer player) {
		if (player == null) {
			return 0;
		}
		int best = 0;
		for (var disc : DiscOrbit.orbiters(player)) {
			if (isEnderDisc(disc.getStack())) {
				best = Math.max(best, disc.getLoyalty());
			}
		}
		return best;
	}

	/**
	 * 按忠诚等级算免疫冷却（刻）：I 5 秒 / II 4 秒 / III+ 3 秒（最低 3 秒）。
	 */
	public static int cooldownTicks(int loyalty) {
		int seconds = loyalty <= 1 ? 5 : loyalty == 2 ? 4 : 3;
		return Math.max(3, seconds) * 20;
	}

	/**
	 * 玩家当前是不是有一枚末影飞盘正在跟随（环绕体）。
	 *
	 * <p>走 DiscOrbit 的环绕体列表，按物品本体判定；没有环绕体 / 不是末影盘 ⇒ false。
	 */
	public static boolean hasFollowingEnderDisc(ServerPlayer player) {
		if (player == null) {
			return false;
		}
		for (var disc : DiscOrbit.orbiters(player)) {
			if (isEnderDisc(disc.getStack())) {
				return true;
			}
		}
		return false;
	}

	/** 玩家当前是否还有「一次免疫」可用（跟随末影盘 + 已充能）。 */
	public static boolean isCharged(ServerPlayer player) {
		if (player == null || !hasFollowingEnderDisc(player)) {
			return false;
		}
		return player.getPersistentData().getBoolean(KEY_CHARGED).orElse(false);
	}

	/**
	 * 消耗掉一次免疫：清 charged、写入下次就绪时刻（按忠诚等级冷却）。
	 *
	 * @return {@code true} = 这次真的挡下了（调用方应取消伤害）
	 */
	public static boolean consume(ServerPlayer player, int loyalty) {
		if (!isCharged(player)) {
			return false;
		}
		player.getPersistentData().putBoolean(KEY_CHARGED, false);
		player.getPersistentData().putLong(KEY_READY_AT,
				player.level().getGameTime() + cooldownTicks(loyalty));
		return true;
	}

	/**
	 * 每次 tick 检查：冷却到了就重新充能（只要还有末影盘在跟随）。
	 */
	public static void tickRecharge(ServerPlayer player) {
		if (player == null || !hasFollowingEnderDisc(player)) {
			if (player != null) {
				player.getPersistentData().putBoolean(KEY_CHARGED, false);
			}
			return;
		}
		var data = player.getPersistentData();
		if (data.getBoolean(KEY_CHARGED).orElse(false)) {
			return;
		}
		long readyAt = data.getLongOr(KEY_READY_AT, 0L);
		if (player.level().getGameTime() >= readyAt) {
			data.putBoolean(KEY_CHARGED, true);
		}
	}
}
