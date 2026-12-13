package full_funny.util;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import full_funny.init.FullFunnyModItems;

/**
 * <b>按材质区分的飞盘有效射程（格）。</b>
 *
 * <h2>玩家要的阶梯</h2>
 * <pre>
 * 铜 &lt; 铁 &lt; 钻石 = 幽匿 = 末影 &lt; 下界合金 = 重盘 &lt; 金（最长）
 *  24    32         40              48            64
 * </pre>
 * 每档相差 8 格：铜 24 / 铁 32 / 钻石 40 / 幽匿 40 / 末影 40 / 下界合金 48 / 重盘 48 / 金 64。
 *
 * <p>「金最长」不是笔误：金质飞盘伤害最低（3）、耐久只有 32，玩家把它定位成
 * <b>轻、远、易碎</b>的侦察 / 骚扰盘，所以射程给到全场最高；下界合金与重盘同为 48
 * （重盘是下界合金级的重型变体，玩家要求两者相等）。
 *
 * <h2>这个数用来干什么</h2>
 * <ul>
 *   <li>出手那一刻准星锁定生物的最大距离（{@code DiscTargeting#lockTarget}）；</li>
 *   <li>飞行中「出手锁定的目标跑远了就解锁」的宽容半径（2 倍射程）；</li>
 *   <li>快捷栏右侧射程指示器：目标在射程内画飞盘本体图标，否则画空飞盘。</li>
 * </ul>
 * 三处<b>共用</b>同一个数，所以「指示器是满盘」和「扔出去真能锁住它」永远等价。
 *
 * <p>另外还要叠上「寻猎」附魔：每级 +1 格（见 {@link #withHunting}）。
 *
 * <p><b>为什么按物品实例判定而不是读物品自带属性：</b>飞盘的「材质」就写在物品本身，
 * 七种飞盘是一一对应的注册项；用一次 {@code ==} 比较比对每个栈做组件查询便宜得多，
 * 而这段代码在每 tick 的目标校验里也会跑到。
 */
public final class DiscReach {

	/** 铜飞盘：最短，24 格。 */
	public static final double COPPER = 24.0D;

	/** 铁飞盘：32 格。 */
	public static final double IRON = 32.0D;

	/** 钻石飞盘：40 格（幽匿飞盘同档）。 */
	public static final double DIAMOND = 40.0D;

	/** 幽匿飞盘：与钻石同档 40 格。 */
	public static final double SCULK = DIAMOND;

	/** 末影飞盘：与钻石 / 幽匿同档 40 格（玩家指定总射程 40）。 */
	public static final double ENDER = DIAMOND;

	/** 下界合金飞盘：48 格（重盘同档）。 */
	public static final double NETHERITE = 48.0D;

	/** 重盘：与下界合金同档 48 格。 */
	public static final double HEAVY = NETHERITE;

	/** 金飞盘：全场最长，64 格（玩家指定）。 */
	public static final double GOLD = 64.0D;

	/**
	 * 兜底射程：空栈 / 认不出的飞盘。
	 *
	 * <p>用历史值 48 —— 万一以后又加了新飞盘却忘了给档位，它至少和改版前的所有飞盘一样，
	 * 不会突然变成打不着。
	 */
	public static final double FALLBACK = NETHERITE;

	private DiscReach() {
	}

	/**
	 * 这枚飞盘的<b>基础</b>射程（不含寻猎）。
	 *
	 * @param stack 任意物品栈；空栈返回 {@link #FALLBACK}
	 */
	public static double of(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return FALLBACK;
		}
		return of(stack.getItem());
	}

	/** 同 {@link #of(ItemStack)}，按物品本体判定。 */
	public static double of(Item item) {
		if (item == null) {
			return FALLBACK;
		}
		if (item == FullFunnyModItems.GOLDEN_THROWING_DISC.get()) {
			return GOLD;
		}
		if (item == FullFunnyModItems.MACE_THROWING_DISC.get()) {
			return HEAVY;
		}
		if (item == FullFunnyModItems.NETHERITE_THROWING_DISC.get()) {
			return NETHERITE;
		}
		if (item == FullFunnyModItems.DIAMOND_THROWING_DISC.get()) {
			return DIAMOND;
		}
		if (item == FullFunnyModItems.SCULK_THROWING_DISC.get()) {
			return SCULK;
		}
		if (item == FullFunnyModItems.ENDER_THROWING_DISC.get()) {
			return ENDER;
		}
		if (item == FullFunnyModItems.IRON_THROWING_DISC.get()) {
			return IRON;
		}
		if (item == FullFunnyModItems.COPPER_THROWING_DISC.get()) {
			return COPPER;
		}
		return FALLBACK;
	}

	/**
	 * 基础射程 + 寻猎加成（每级 +1 格）。
	 *
	 * <p>寻猎现在能附在<b>所有飞盘</b>上（{@code hunting.json} 用 {@code #full_funny:throwing_discs}）：
	 * 重盘用它扩追踪半径，普通飞盘用它做飞行途中的自动索敌。借用重盘特性时读的是重盘上的等级，
	 * 加在<b>被扔出那枚飞盘自己的</b>基础射程上。
	 */
	public static double withHunting(double base, int huntingLevel) {
		return base + Math.max(0, huntingLevel);
	}
}
