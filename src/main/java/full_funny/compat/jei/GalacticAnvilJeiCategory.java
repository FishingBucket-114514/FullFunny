package full_funny.compat.jei;

import java.util.List;

import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.category.AbstractRecipeCategory;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/** JEI 里的「银河砧」配方页：输入物品 + 龙息，右击银河砧完成。 */
public final class GalacticAnvilJeiCategory extends AbstractRecipeCategory<GalacticAnvilJeiRecipe> {

	/**
	 * 26.1.2 / JEI 29：{@code mezz.jei.api.recipe.RecipeType} 已标记为待删除，
	 * 改用 {@link IRecipeType}（{@code RecipeType.create(...)} 的等价物在
	 * {@code IRecipeType.create(String, String, Class)}）。
	 */
	public static final IRecipeType<GalacticAnvilJeiRecipe> TYPE =
			IRecipeType.create(FullFunnyMod.MODID, "galactic_anvil", GalacticAnvilJeiRecipe.class);

	private static final int WIDTH = 124;
	private static final int HEIGHT = 72;
	private static final int SLOT = 18;
	private static final int GAP = 2;
	private static final int INPUT_X = 4;
	private static final int INPUT_Y = 4;
	private static final int OUTPUT_X = 98;
	private static final int DESCRIPTION_Y = 27;
	private static final int TEXT_COLOR = 0xFF404040;

	private final IDrawable background;
	private final IDrawable slot;
	private final IDrawable outputSlot;

	public GalacticAnvilJeiCategory(IGuiHelper guiHelper) {
		super(TYPE,
				Component.translatable("jei.full_funny.galactic_anvil"),
				guiHelper.createDrawableItemStack(new ItemStack(FullFunnyModItems.GALACTIC_ANVIL.get())),
				WIDTH, HEIGHT);
		this.background = guiHelper.createBlankDrawable(WIDTH, HEIGHT);
		this.slot = guiHelper.getSlotDrawable();
		this.outputSlot = guiHelper.getOutputSlot();
	}

	/**
	 * 26.1.2：JEI 删除了 {@code IRecipeCategory#getBackground()}，背景改成在
	 * {@code createRecipeExtras} 里挂 drawable / widget。
	 * 这里仍然挂原来那张 {@code createBlankDrawable(WIDTH, HEIGHT)}（本来就什么都不画，
	 * 只是占位），视觉与 1.21.1 完全一致。
	 */
	@Override
	public void createRecipeExtras(IRecipeExtrasBuilder builder, GalacticAnvilJeiRecipe recipe, IFocusGroup focuses) {
		builder.addDrawable(this.background, 0, 0);
	}

	@Override
	public void setRecipe(IRecipeLayoutBuilder builder, GalacticAnvilJeiRecipe recipe, IFocusGroup focuses) {
		List<ItemStack> inputs = recipe.inputs();
		for (int i = 0; i < inputs.size() && i < 4; i++) {
			// JEI 29：{@code addItemStack(ItemStack)} 已标记为待删除，统一用 {@code add(...)}。
			builder.addInputSlot(INPUT_X + i * (SLOT + GAP), INPUT_Y)
					.add(inputs.get(i))
					.setStandardSlotBackground();
		}
		builder.addOutputSlot(OUTPUT_X, INPUT_Y)
				.add(recipe.output())
				.setOutputSlotBackground();
	}

	@Override
	// 26.1.2：JEI 的 IRecipeCategory#draw 第三个参数从 GuiGraphics 换成 GuiGraphicsExtractor
	// （原版 GUI 整体改成了 render state 范式，JEI 26.1 也跟着换了绘制入口）。
	public void draw(GalacticAnvilJeiRecipe recipe, IRecipeSlotsView slotsView, GuiGraphicsExtractor graphics,
			double mouseX, double mouseY) {
		int count = Math.min(4, recipe.inputs().size());
		for (int i = 0; i < count; i++) {
			this.slot.draw(graphics, INPUT_X + i * (SLOT + GAP) - 1, INPUT_Y - 1);
		}
		this.outputSlot.draw(graphics, OUTPUT_X - 1, INPUT_Y - 1);

		// 把配方说明画在格子下面：例如“用3瓶龙息右击包含重锤的银河砧”。
		Font font = Minecraft.getInstance().font;
		// 26.1.2：GuiGraphics#drawWordWrap 换成 GuiGraphicsExtractor#textWithWordWrap（参数含义相同）。
		graphics.textWithWordWrap(font, recipe.description(), INPUT_X, DESCRIPTION_Y, WIDTH - INPUT_X * 2, TEXT_COLOR);
	}
}
