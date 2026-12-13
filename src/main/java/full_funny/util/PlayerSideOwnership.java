package full_funny.util;

import org.jspecify.annotations.Nullable;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 判断一个飞盘的<b>主人是不是「玩家这一边」</b>（玩家本人 / 玩家的驯服宠物）。
 *
 * <p>玩家要求（无敌帧口径）：
 * <ul>
 *   <li><b>玩家</b>、以及<b>玩家的驯服生物</b>（狼 / 狗，泛指一切有玩家主人的
 *       {@link OwnableEntity}）扔出的飞盘 ⇒ <b>可以无视无敌帧</b>；</li>
 *   <li><b>怪物</b>（僵尸 / 骷髅 / 溺尸等自然生成的敌对生物）扔出的飞盘 ⇒
 *       <b>不能</b>无视无敌帧，命中玩家时遵守原版受击无敌。</li>
 * </ul>
 *
 * <p>判定只看「主人是谁」，不看被打的靶子 —— 玩家飞盘打怪、打玩家都无视无敌；
 * 怪物飞盘打谁都不无视。没有主人（发射器 / 命令召出）按<b>怪物</b>处理（保守）。
 */
public final class PlayerSideOwnership {

	private PlayerSideOwnership() {
	}

	/** 主人是否属于玩家阵营（玩家本人 / 有玩家主人的驯服生物）。 */
	public static boolean isPlayerSide(@Nullable Entity owner) {
		if (owner == null) {
			return false;
		}
		if (owner instanceof Player) {
			return true;
		}
		// 狼 / 狗 / 猫 / 马 / 鹦鹉 …… 只要主人是玩家就算玩家阵营。
		if (owner instanceof OwnableEntity ownable && ownable.getOwner() instanceof Player) {
			return true;
		}
		return false;
	}
}
