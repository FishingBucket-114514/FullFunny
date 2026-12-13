package full_funny.util;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

import full_funny.item.ThrowingDiscItem;

/**
 * <b>忠诚武器「首次获得」门控</b>（玩家要求）。
 *
 * <p>规则：
 * <ul>
 *   <li>带<b>忠诚飞盘</b>的怪物，只在玩家<b>第一次获得忠诚飞盘</b>之后才会生成；</li>
 *   <li>带<b>忠诚三叉戟</b>的怪物，只在玩家<b>第一次获得三叉戟</b>之后才会生成。</li>
 * </ul>
 *
 * <p>「首次获得」判定：任意玩家背包 41 格（{@code getItem(0..40)}：主背包 + 护甲 + 副手）
 * 出现过对应物品即算。扫描在 {@link #scanPlayers(ServerLevel)} 里每 20 刻做一次，命中后把
 * 标记写进<b>该玩家的 persistent data</b>（随玩家存档持久化，跨世界 / 重进游戏保留）。
 * 一旦任一玩家解锁，整个世界永久解锁（多人联机任意人拿到都算）。
 *
 * <p>为什么用玩家 NBT 而不是 SavedData：26.1.2 的 {@code SavedData} 要配 Codec +
 * {@code SavedDataType} 注册；而「首次获得」本来就是玩家个体事件，挂在玩家身上最自然，
 * 也省掉一整套存档样板代码。
 */
public final class LoyaltyUnlockTracker {

	/** 玩家 persistent data 键：曾持有忠诚飞盘。 */
	private static final String KEY_DISC = "full_funny_got_loyalty_disc";
	/** 玩家 persistent data 键：曾持有三叉戟（任意附魔）。 */
	private static final String KEY_TRIDENT = "full_funny_got_trident";

	private LoyaltyUnlockTracker() {
	}

	/**
	 * 扫描服务端所有玩家，把新获得的忠诚武器记进各自的 persistent data。
	 * 由 {@code LoyaltyUnlockEvents} 每 20 刻调用一次。
	 */
	public static void scanPlayers(ServerLevel level) {
		var loyalty = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
				.getOrThrow(Enchantments.LOYALTY);
		for (Player player : level.players()) {
			if (!(player instanceof ServerPlayer serverPlayer)) {
				continue;
			}
			boolean hasDisc = serverPlayer.getPersistentData().getBoolean(KEY_DISC).orElse(false);
			boolean hasTrident = serverPlayer.getPersistentData().getBoolean(KEY_TRIDENT).orElse(false);
			if (hasDisc && hasTrident) {
				continue;
			}
			boolean foundDisc = false;
			boolean foundTrident = false;
			// 0~35 主背包 + 热键栏；36~39 护甲；40 副手。
			for (int slot = 0; slot <= 40; slot++) {
				ItemStack stack = serverPlayer.getInventory().getItem(slot);
				if (stack.isEmpty()) {
					continue;
				}
				if (!foundDisc && stack.getItem() instanceof ThrowingDiscItem
						&& EnchantmentHelper.getItemEnchantmentLevel(loyalty, stack) > 0) {
					foundDisc = true;
				}
				if (!foundTrident && stack.getItem() == Items.TRIDENT) {
					foundTrident = true;
				}
				if (foundDisc && foundTrident) {
					break;
				}
			}
			if (foundDisc && !hasDisc) {
				serverPlayer.getPersistentData().putBoolean(KEY_DISC, true);
			}
			if (foundTrident && !hasTrident) {
				serverPlayer.getPersistentData().putBoolean(KEY_TRIDENT, true);
			}
		}
	}

	/** 世界内是否已有玩家获得过忠诚飞盘（怪物忠诚飞盘生成的前置条件）。 */
	public static boolean loyaltyDiscUnlocked(ServerLevel level) {
		for (Player player : level.players()) {
			if (player.getPersistentData().getBoolean(KEY_DISC).orElse(false)) {
				return true;
			}
		}
		return false;
	}

	/** 世界内是否已有玩家获得过三叉戟（怪物忠诚三叉戟生成的前置条件）。 */
	public static boolean tridentUnlocked(ServerLevel level) {
		for (Player player : level.players()) {
			if (player.getPersistentData().getBoolean(KEY_TRIDENT).orElse(false)) {
				return true;
			}
		}
		return false;
	}
}
