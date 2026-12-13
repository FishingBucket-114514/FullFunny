package full_funny.client;

import java.lang.reflect.Field;
import java.util.List;

import org.jspecify.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModTabs;

/**
 * <b>给带组件的本模组物品补回「所属创造标签页」那行蓝字</b>（纯客户端兜底）。
 *
 * <h2>原版为什么会漏</h2>
 * 创造栏的 {@code CreativeModeInventoryScreen#getTooltipFromContainerItem} 会遍历所有
 * <b>没有搜索栏</b>的标签页，对每个调 {@code CreativeModeTab#contains(stack)}，命中就把标签页
 * 标题（蓝色）插到 tooltip 第 1 行。而 {@code contains} 是
 * {@code displayItemsSearchTab.contains(stack)} —— {@code ItemStack} <b>全组件精确相等</b>
 * （{@code ItemStackLinkedSet.createTypeAndComponentsSet()}）。创造栏里登记的是干净的
 * {@code new ItemStack(item)}，药水飞盘多了 {@code POTION_DISC}、磨损的多了 {@code DAMAGE}、
 * 附魔 / 改名的同理 ⇒ 永远不相等 ⇒ 蓝字消失。
 *
 * <h2>两种补法（互补，不会重复）</h2>
 * <ol>
 *   <li>{@code CreativeTabLabelMixin} 放宽 {@code contains}：本模组物品按「同一物品」命中；</li>
 *   <li>本类在 {@code ItemTooltipEvent} 里补一行 —— <b>mixin 生效与否都能显示</b>。
 *       两者共用同一个开关：{@code tab.contains(stack)} 为 {@code true} 时说明原版（或 mixin
 *       放宽后的原版）会自己加，这里就跳过；只有它返回 {@code false} 时才补。</li>
 * </ol>
 *
 * <h2>为什么还要判「分类页」</h2>
 * 原版在<b>选中的是分类标签页</b>（{@code Type.CATEGORY}）且悬停的是创造栏格子时，
 * <b>整段跳过</b>标签行（在分类页里你本来就知道自己在哪个标签页）。
 * 这里照抄这条规则，避免出现「同一页里干净的盘没有蓝字、药水盘却有」的割裂感。
 * {@code CreativeModeInventoryScreen.selectedTab} 是私有静态字段，只能反射读；读不到时
 * 退化成「不在分类页」，宁可多显示也不漏。
 */
final class CreativeTabLabel {

	/** 本模组命名空间（只处理自己的物品，别去动原版 / 其它模组）。 */
	private static final String NAMESPACE = FullFunnyMod.MODID;

	/** 缓存反射到的 {@code CreativeModeInventoryScreen.selectedTab}（{@code null} = 读不到）。 */
	private static @Nullable Field selectedTabField;
	private static boolean selectedTabLooked = false;

	private CreativeTabLabel() {
	}

	/**
	 * 需要时把标签页标题插到 tooltip 第 1 行（物品名正下方）。
	 *
	 * @param tooltip {@code ItemTooltipEvent#getToolTip()} 的可变列表
	 * @param stack   当前悬停的物品
	 */
	static void maybeAdd(List<Component> tooltip, ItemStack stack) {
		// 只有创造模式物品栏里才谈得上「所属标签页」。
		if (stack.isEmpty() || !(Minecraft.getInstance().screen instanceof CreativeModeInventoryScreen)) {
			return;
		}
		Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
		if (id == null || !NAMESPACE.equals(id.getNamespace())) {
			return;
		}
		CreativeModeTab tab = FullFunnyModTabs.FULL_FUNNY.get();
		// 原版遍历时显式跳过带搜索栏的标签页（搜索页本身就不该显示「属于搜索页」）。
		if (tab.hasSearchBar()) {
			return;
		}
		// ★ 关键开关：能精确匹配（干净物品）或 mixin 已放宽到命中时，原版会自己插这行，别重复。
		if (tab.contains(stack)) {
			return;
		}
		// 分类页里原版本来就不显示标签行，保持一致。
		if (isCategoryTabSelected()) {
			return;
		}

		Component title = tab.getDisplayName().copy().withStyle(ChatFormatting.BLUE);
		// 防御性查重：万一别的模组 / 以后的版本已经加过同一行标题，就不再插第二条。
		String plain = title.getString();
		for (Component line : tooltip) {
			if (line.getString().equals(plain)) {
				return;
			}
		}
		if (tooltip.isEmpty()) {
			tooltip.add(title);
		} else {
			tooltip.add(1, title);
		}
	}

	/** 当前选中的是不是分类标签页（{@code Type.CATEGORY}）。读不到就当「不是」。 */
	private static boolean isCategoryTabSelected() {
		Field field = selectedTabField();
		if (field == null) {
			return false;
		}
		try {
			return field.get(null) instanceof CreativeModeTab tab
					&& tab.getType() == CreativeModeTab.Type.CATEGORY;
		} catch (IllegalAccessException | RuntimeException ignored) {
			return false;
		}
	}

	/** 反射并缓存 {@code selectedTab}；失败只记一次，后续直接走「读不到」分支。 */
	private static @Nullable Field selectedTabField() {
		if (!selectedTabLooked) {
			selectedTabLooked = true;
			try {
				Field field = CreativeModeInventoryScreen.class.getDeclaredField("selectedTab");
				field.setAccessible(true);
				selectedTabField = field;
			} catch (Throwable ignored) {
				selectedTabField = null;
			}
		}
		return selectedTabField;
	}
}
