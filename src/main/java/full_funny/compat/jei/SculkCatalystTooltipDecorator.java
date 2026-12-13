package full_funny.compat.jei;

import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.category.extensions.IRecipeCategoryDecorator;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;

import full_funny.util.WardenCatalystProvenance;

/**
 * <b>JEI 锻造配方页里，把「由监守者掉落」补到幽匿催发体的 tooltip 上。</b>
 *
 * <p>为什么不直接把展示槽换成「带监守者标记」的那枚物品：26.1.2 的 {@code Ingredient}
 * 只由 {@code HolderSet<Item>} 构成（{@code Ingredient.of(...)} 没有 {@code ItemStack} 重载），
 * 数据组件在构造原料时就丢了 —— JEI 拿到的永远是<b>默认</b>催发体，于是物品 tooltip 里
 * 那行来源说明（{@code WardenCatalystEvents#onTooltip}，只在带组件时生效）自然不出现。
 *
 * <p>所以改从 JEI 侧补：给原版「锻造台」分类挂一个装饰器，只有当鼠标停在
 * <b>本模组那条展示配方</b>的催发体槽位上时，才往 tooltip 末尾追加那一行 ——
 * 文字 / 颜色 / 斜体全部走 {@link WardenCatalystProvenance#tooltipLine()}，
 * 与游戏内物品 tooltip 逐字一致（玩家要求「字体格式保持一致」）。
 *
 * <p>只认我们自己那条 {@code full_funny:jei/sculk_disc_display}：原版真实配方的槽位
 * 一律不动，免得玩家以为随便一个催发体也能锻造。
 */
public final class SculkCatalystTooltipDecorator
		implements IRecipeCategoryDecorator<RecipeHolder<SmithingRecipe>> {

	@Override
	public void decorateTooltips(ITooltipBuilder tooltip, RecipeHolder<SmithingRecipe> recipe,
			IRecipeCategory<RecipeHolder<SmithingRecipe>> recipeCategory,
			IRecipeSlotsView recipeSlotsView, double mouseX, double mouseY) {
		if (!recipe.id().equals(FullFunnyJeiPlugin.SCULK_DISC_DISPLAY_ID)) {
			return;
		}
		// 两条判据任一成立就补：
		//   1. 鼠标确实停在那枚催发体上（槽位坐标口径与 recipe 相对坐标一致）；
		//   2. 兜底 —— tooltip 的第一行就是催发体的名字（某些版本里装饰器拿不到
		//      有效的槽位坐标，此时按「正在显示谁的 tooltip」判断同样可靠）。
		if (isHoveringCatalystSlot(recipeSlotsView, mouseX, mouseY) || tooltipShowsCatalyst(tooltip)) {
			tooltip.add(WardenCatalystProvenance.tooltipLine());
		}
	}

	/** 鼠标是不是停在本配方那枚幽匿催发体上。 */
	private static boolean isHoveringCatalystSlot(IRecipeSlotsView slotsView, double mouseX, double mouseY) {
		for (IRecipeSlotView slot : slotsView.getSlotViews()) {
			if (slot instanceof IRecipeSlotDrawable drawable
					&& drawable.isMouseOver(mouseX, mouseY)
					&& slot.getItemStacks().anyMatch(stack -> stack.is(Items.SCULK_CATALYST))) {
				return true;
			}
		}
		return false;
	}

	/** 正在构建的 tooltip 第一行是不是催发体的名字（多语言安全）。 */
	private static boolean tooltipShowsCatalyst(ITooltipBuilder tooltip) {
		String name = new ItemStack(Items.SCULK_CATALYST).getHoverName().getString();
		for (var line : tooltip.getLines()) {
			var text = line.left();
			return text.isPresent() && text.get().getString().equals(name);
		}
		return false;
	}
}
