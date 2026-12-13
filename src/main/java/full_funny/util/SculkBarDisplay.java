package full_funny.util;

/**
 * 幽匿飞盘的「进度条显示哪一个」开关（<b>纯客户端观感</b>，不参与任何服务端判定）。
 *
 * <p>玩家要求：在物品栏里 <b>Ctrl + 右键</b> 这枚飞盘，在「攻击累计次数条」和「耐久值条」
 * 之间切换，<b>默认显示耐久值条</b>。
 *
 * <p>为什么不把这个状态存进物品组件：它只影响本机怎么画那条 13 像素的小条，
 * 存进物品反而会让「同一枚飞盘在两个人眼里显示不一样」变成需要同步的状态；
 * 而且为了它发一个客户端 → 服务端的包，会让「Ctrl + 右键」在延迟高时手感发粘。
 * 所以这里就是一个静态开关，随游戏启动重置（等价于「每个会话默认显示耐久」）。
 */
public final class SculkBarDisplay {

	/** {@code false} = 耐久值条（默认），{@code true} = 攻击累计次数条。 */
	private static boolean showAttacks;

	private SculkBarDisplay() {
	}

	public static boolean showsAttacks() {
		return showAttacks;
	}

	/** 在两种条之间切换，返回切换后是否显示攻击累计次数条。 */
	public static boolean toggle() {
		showAttacks = !showAttacks;
		return showAttacks;
	}
}
