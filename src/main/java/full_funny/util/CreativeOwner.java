package full_funny.util;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;

/**
 * <b>「无限材料」判定</b>（玩家要求）：创造模式玩家本人，以及<b>主人是创造模式玩家</b>的
 * 驯服生物（典型场景就是玩家的狗叼着飞盘替主人出手）。
 *
 * <p>飞盘的消耗只有两种：耐久与药水残留量。创造玩家 / 创造玩家的狗在投掷、砸击、盾反、
 * 环绕攻击、药水命中时都<b>不扣</b>这两项，效果本身照常生效 —— 与原版创造模式工具
 * {@code hurtAndBreak} 自动跳过的口径一致。
 *
 * <p>为什么单独抽一个工具类：飞盘的消耗入口分散在
 * {@code ThrowingDiscEntity#wearOut}、{@code PotionDiscEffects#spend}、
 * {@code WolfThrowDiscGoal#throwDisc}、{@code DiscOrbit#wear / #wearMob} 等多处，
 * 每一处都自己判一次 {@code Player#hasInfiniteMaterials()} 很容易漏；统一走这里，
 * 以后再加消耗入口也不用重复写「是不是创造玩家 / 创造玩家的狗」。
 */
public final class CreativeOwner {

	private CreativeOwner() {
	}

	/**
	 * 这个「使用飞盘的主体」是否处于无限材料状态。
	 *
	 * @param entity 飞盘的主人：玩家本人、叼着飞盘的狼（{@link OwnableEntity}），
	 *               或飞盘变种生物（骷髅 / 猪灵射手）
	 * @return {@code true} = 创造模式玩家本人 / 主人是创造模式玩家的驯服生物 / 飞盘变种生物
	 */
	public static boolean hasInfiniteMaterials(Entity entity) {
		if (entity == null) {
			return false;
		}
		if (entity instanceof Player player) {
			return player.hasInfiniteMaterials();
		}
		// ★ 玩家要求：飞盘变种生物使用飞盘时「和创造模式一样不产生损耗」。
		//   用永久身份标记识别（退役成近战后仍在），覆盖飞行磨损 / 药水残留 / 环绕磨损
		//   等全部走本方法的消耗入口；出手那 1 点耐久在 MobDiscThrower#throwAt 另行跳过。
		//   狼等其它生物不受影响（它们没有这个标记）。
		if (entity instanceof net.minecraft.world.entity.Mob mob
				&& full_funny.entity.MobDiscEquipment.isVariant(mob)) {
			return true;
		}
		if (entity instanceof OwnableEntity ownable) {
			return ownable.getOwner() instanceof Player player && player.hasInfiniteMaterials();
		}
		return false;
	}
}
