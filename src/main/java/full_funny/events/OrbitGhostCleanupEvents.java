package full_funny.events;

/**
 * <b>「幽灵部署」巡检 —— 已停用。</b>
 *
 * <p>玩家后来改了口径：<b>移动、复制物品都不再切换形态</b>，同一个 orbit id 允许在背包里
 * 出现多份（创造模式中键复制 / {@code /give} 带组件的物品），它们照旧保持跟随外观；
 * 只有「丢弃」和「转移到别的容器」才取消绑定。
 *
 * <p>因此这里不再调用 {@code DiscOrbit.pruneGhostDeployments}（那会把没有实体 / 重复的
 * 组件清掉，正是玩家不想要的「复制就切回普通形态」）。保留空类只为兼容旧引用，
 * 取消绑定的入口现在集中在：
 * <ul>
 *   <li>{@code ThrowingDiscItem#onDroppedByPlayer} / {@code OrbitTridentHandler#onToss}（丢弃）；</li>
 *   <li>{@code DiscOrbit#cancelBindingsInOpenContainers}（转移到别的容器）。</li>
 * </ul>
 */
public final class OrbitGhostCleanupEvents {

	private OrbitGhostCleanupEvents() {
	}
}
