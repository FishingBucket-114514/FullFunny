package full_funny;

import net.minecraft.world.item.ItemStack;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;

import full_funny.init.FullFunnyModItems;
import full_funny.init.FullFunnyModTabs;

/**
 * 把「旋风发射器」补进 <b>FullFunny</b> 创造标签页。
 *
 * <p>为什么不用改 {@code FullFunnyModTabs}：那个文件是 <b>MCreator 生成文件</b>（文件头写着
 * {@code This file will be REGENERATED}），每次「再生成代码」都会把手工加进去的
 * {@code tabData.accept(FullFunnyModItems.WHIRLWIND_LAUNCHER.get())} 抹掉 —— 玩家已经踩过一次
 * ✗（2026-10-17 那次再生成后物品从标签页消失）。
 *
 * <p>用 {@link BuildCreativeModeTabContentsEvent} 在<b>每个标签页构建时</b>补一条，与本文件是否被
 * 生成无关。
 *
 * <h2>★ 这里必须自己查重（2026-10-17 的崩溃原因）</h2>
 * <p>NeoForge 21.1.216 的 {@link BuildCreativeModeTabContentsEvent#accept(ItemStack)} <b>不是幂等的</b>：
 * 它内部走 {@code assertNewEntryDoesNotAlreadyExists}，条目已在列表里就抛
 * {@code IllegalArgumentException: Itemstack 1 full_funny:whirlwind_launcher already exists in the tab's list}
 * （见 {@code BuildCreativeModeTabContentsEvent.java:94 → :196}）。而标签页自己的
 * {@code displayItems}（{@code FullFunnyModTabs}，MCreator 生成的那段）<b>先</b>把条目灌进
 * {@code parentEntries / searchEntries}，<b>然后</b>才发这个事件（{@code EventHooks#onCreativeModeTabBuildContents}），
 * 于是「生成文件里有那一行 + 这里再 accept 一次」= 必崩 —— 而且崩在
 * {@code InventoryScreen.init → CreativeModeInventoryScreen.tryRebuildTabContents}（按 E 打开物品栏的瞬间）。
 *
 * <p>所以：只在<b>标签页里确实没有这个物品</b>时才 accept。这样两种再生成结果都安全：
 * <ul>
 *   <li>生成文件里<b>没有</b>那一行 ⇒ 这里补上（物品不会从标签页消失）；</li>
 *   <li>生成文件里<b>有</b>那一行 ⇒ 这里什么都不做（不会重复、不会崩）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class FullFunnyTabAdditions {

	private FullFunnyTabAdditions() {
	}

	@SubscribeEvent
	public static void onBuildTabContents(BuildCreativeModeTabContentsEvent event) {
		if (!event.getTabKey().equals(FullFunnyModTabs.FULL_FUNNY.getKey())) {
			return;
		}

		// 旋风发射器 + 七种飞盘 + 重盘，逐个按「物品」查重后补入（accept 不是幂等的，见类注释）。
		acceptIfMissing(event, FullFunnyModItems.WHIRLWIND_LAUNCHER.get());
		acceptIfMissing(event, FullFunnyModItems.COPPER_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.IRON_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.GOLDEN_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.DIAMOND_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.NETHERITE_THROWING_DISC.get());
		// ★ 玩家要求：末影飞盘排在最前、幽匿飞盘排重盘前面。
		//   最终顺序：… → 下界合金 → 末影 → 幽匿 → 重盘。
		acceptIfMissing(event, FullFunnyModItems.ENDER_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.SCULK_THROWING_DISC.get());
		acceptIfMissing(event, FullFunnyModItems.MACE_THROWING_DISC.get());
		// ★ 变种刷怪蛋排在飞盘下面（玩家要求）。只保留远程变种，顺序按原版创造栏：
		//   骷髅 → 流浪者 → 沼骸 → 焦骸 → 猪灵；「飞盘在三叉戟生物前面」⇒ 忠诚三叉戟溺尸挪到末尾。
		acceptIfMissing(event, FullFunnyModItems.SKELETON_DISC_SPAWN_EGG.get());
		acceptIfMissing(event, FullFunnyModItems.STRAY_DISC_SPAWN_EGG.get());
		acceptIfMissing(event, FullFunnyModItems.BOGGED_DISC_SPAWN_EGG.get());
		acceptIfMissing(event, FullFunnyModItems.PARCHED_DISC_SPAWN_EGG.get());
		acceptIfMissing(event, FullFunnyModItems.PIGLIN_DISC_SPAWN_EGG.get());
		acceptIfMissing(event, FullFunnyModItems.LOYALTY_TRIDENT_DROWNED_SPAWN_EGG.get());
	}

	/** 标签页里没有这一件物品时才加进去。 */
	private static void acceptIfMissing(BuildCreativeModeTabContentsEvent event, net.minecraft.world.item.Item item) {
		ItemStack entry = new ItemStack(item);
		if (containsItem(event.getParentEntries(), entry) || containsItem(event.getSearchEntries(), entry)) {
			// 已经在列表里：accept 再写一次会抛 IllegalArgumentException
			return;
		}
		event.accept(entry);
	}

	/**
	 * 按「物品」判断是否已在列表里（不比较数量 / 组件：这里要防的是同一个物品重复出现）。
	 * 参数用 {@link Iterable} 而不是 fastutil 的 {@code ObjectSortedSet}，免得把 fastutil 类型带进本类。
	 */
	private static boolean containsItem(Iterable<ItemStack> entries, ItemStack entry) {
		for (ItemStack existing : entries) {
			if (existing.getItem() == entry.getItem()) {
				return true;
			}
		}
		return false;
	}
}
