package full_funny.compat.jei;

import java.util.List;
import java.util.Optional;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/** JEI 联动：银河砧配方/用途，以及无阻剂酿造说明。 */
@JeiPlugin
public final class FullFunnyJeiPlugin implements IModPlugin {

	@Override
	public Identifier getPluginUid() {
		return Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "jei_plugin");
	}

	@Override
	public void registerCategories(IRecipeCategoryRegistration registration) {
		registration.addRecipeCategories(new GalacticAnvilJeiCategory(registration.getJeiHelpers().getGuiHelper()));
	}

	@Override
	public void registerRecipes(IRecipeRegistration registration) {
		ItemStack damagedSword = new ItemStack(Items.IRON_SWORD);
		damagedSword.setDamageValue(100);
		ItemStack repairedSword = new ItemStack(Items.IRON_SWORD);
		ItemStack dragonBreath3 = new ItemStack(Items.DRAGON_BREATH, 3);

		registration.addRecipes(GalacticAnvilJeiCategory.TYPE, List.of(
				new GalacticAnvilJeiRecipe(
						List.of(damagedSword, dragonBreath3),
						repairedSword,
						Component.translatable("jei.full_funny.galactic_anvil.repair")),
				new GalacticAnvilJeiRecipe(
						List.of(new ItemStack(Items.MACE), dragonBreath3),
						new ItemStack(FullFunnyModItems.SUPERNOVA_WARHAMMER.get()),
						Component.translatable("jei.full_funny.galactic_anvil.transform")),
				// 重盘现在是锻造台配方（smithing_transform），JEI 会自动从配方表里读到，
				// 这里不再单独展示银河砧转化。
				new GalacticAnvilJeiRecipe(
						List.of(new ItemStack(Items.ANVIL),
								new ItemStack(Items.AMETHYST_SHARD),
								new ItemStack(Items.DRAGON_BREATH)),
						new ItemStack(FullFunnyModItems.GALACTIC_ANVIL.get()),
						Component.translatable("jei.full_funny.galactic_anvil.craft"))));

		// ★ 幽匿飞盘的锻造配方是自定义 Recipe（{@code full_funny:sculk_disc}，要在
		//   matches 里校验「催发体必须是监守者掉落的」）。JEI 的原版锻造分类只认
		//   {@link SmithingTransformRecipe}（见 SmithingTransformCategoryExtension），
		//   自定义 Recipe 即使实现了 SmithingRecipe 也不会被它收进去 —— 所以这里
		//   额外注册一条<b>仅展示用</b>的标准锻造配方，让 JEI 里能查到这条配方。
		//   实际合成仍然走自定义配方（多一道催发体来源校验），这条只影响 JEI 显示。
		registration.addRecipes(RecipeTypes.SMITHING, List.of(sculkDiscDisplayRecipe()));
	}

	/**
	 * 幽匿飞盘的「仅展示」锻造配方：监守盔甲纹饰 + 钻石飞盘 + 幽匿催发体 ⇒ 幽匿飞盘。
	 *
	 * <p>用原版 {@link SmithingTransformRecipe} 只是为了能被 JEI 的锻造分类识别；
	 * 它不会被注册进 {@code RecipeManager}，因此不影响实际合成逻辑。
	 *
	 * <p>★ 「由监守者掉落」的提示行由 {@link SculkCatalystTooltipDecorator} 补在这个页面
	 * 的催发体槽位上（26.1.2 的 {@code Ingredient} 只能装 {@code ItemLike}，
	 * 带组件的那枚物品塞不进来，所以改在 JEI 侧加 tooltip）。
	 */
	private static RecipeHolder<SmithingRecipe> sculkDiscDisplayRecipe() {
		SmithingTransformRecipe recipe = new SmithingTransformRecipe(
				new Recipe.CommonInfo(true),
				Optional.of(Ingredient.of(Items.WARD_ARMOR_TRIM_SMITHING_TEMPLATE)),
				Ingredient.of(FullFunnyModItems.DIAMOND_THROWING_DISC.get()),
				Optional.of(Ingredient.of(Items.SCULK_CATALYST)),
				new ItemStackTemplate(FullFunnyModItems.SCULK_THROWING_DISC.get()));
		return new RecipeHolder<SmithingRecipe>(SCULK_DISC_DISPLAY_ID, recipe);
	}

	/** 上面那条「仅展示」配方的 id（装饰器靠它认页面）。 */
	static final ResourceKey<Recipe<?>> SCULK_DISC_DISPLAY_ID = ResourceKey.create(Registries.RECIPE,
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "jei/sculk_disc_display"));

	/**
	 * ★ 玩家要求：JEI 里这枚幽匿催发体也要提示「由监守者掉落」。
	 *
	 * <p>挂在原版「锻造台」分类上，只影响我们自己那条展示配方（见
	 * {@link SculkCatalystTooltipDecorator}）。
	 */
	@Override
	public void registerAdvanced(IAdvancedRegistration registration) {
		registration.addRecipeCategoryDecorator(RecipeTypes.SMITHING,
				new SculkCatalystTooltipDecorator());
	}

	@Override
	public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
		// JEI 29：{@code addRecipeCatalyst(ItemStack, IRecipeType...)} 与旧的
		// {@code mezz.jei.api.recipe.RecipeType} 都已标记为待删除，改用新的
		// {@code addCraftingStation(IRecipeType, ItemLike...)}。
		registration.addCraftingStation(GalacticAnvilJeiCategory.TYPE,
				FullFunnyModItems.GALACTIC_ANVIL.get());
	}
}
