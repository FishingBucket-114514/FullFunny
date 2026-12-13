package full_funny.recipe;

import java.util.List;
import java.util.Optional;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SimpleSmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.crafting.TransmuteRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.level.Level;

import full_funny.util.WardenCatalystProvenance;

/**
 * <b>幽匿飞盘：监守盔甲纹饰 + 钻石飞盘 + 监守者掉落的幽匿催发体 ⇒ 幽匿飞盘（锻造台）</b>。
 *
 * <h3>为什么不用原版 {@code minecraft:smithing_transform}</h3>
 * <p>原版锻造转化只按 {@link Ingredient} 比对物品，<b>看不到数据组件</b>。玩家要求
 * 「幽匿催发体必须是监守者掉落的」，所以这里在 {@link #matches} 里多查一道
 * {@link WardenCatalystProvenance#isMarked(ItemStack)}：普通催发体（自然生成、幽匿蔓延、
 * 创造模式背包里的）放进去不会出产物。
 *
 * <h3>保留飞盘信息</h3>
 * <p>{@link #assemble} 复用原版 {@link TransmuteRecipe#createWithOriginalComponents}，
 * 把输入钻石飞盘的整份组件补丁（附魔 / 名字 / 上次耐久 / 铁砧惩罚 / 药水残留 / Lore）
 * 原样搬到幽匿飞盘上，和原版下界合金升级完全一致。
 *
 * <h3>JEI</h3>
 * <p>{@link #display()} 按原版锻造配方生成展示槽位，JEI 会自动从配方表读到，
 * 不再需要手写一条「展示用」工作台配方。
 */
public class SculkDiscRecipe extends SimpleSmithingRecipe {

	public static final MapCodec<SculkDiscRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			Recipe.CommonInfo.MAP_CODEC.forGetter(recipe -> recipe.commonInfo),
			Ingredient.CODEC.optionalFieldOf("template").forGetter(recipe -> recipe.template),
			Ingredient.CODEC.fieldOf("base").forGetter(recipe -> recipe.base),
			Ingredient.CODEC.optionalFieldOf("addition").forGetter(recipe -> recipe.addition),
			ItemStackTemplate.CODEC.fieldOf("result").forGetter(recipe -> recipe.result)
	).apply(instance, SculkDiscRecipe::new));

	public static final StreamCodec<RegistryFriendlyByteBuf, SculkDiscRecipe> STREAM_CODEC =
			StreamCodec.composite(
					Recipe.CommonInfo.STREAM_CODEC, recipe -> recipe.commonInfo,
					Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, recipe -> recipe.template,
					Ingredient.CONTENTS_STREAM_CODEC, recipe -> recipe.base,
					Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, recipe -> recipe.addition,
					ItemStackTemplate.STREAM_CODEC, recipe -> recipe.result,
					SculkDiscRecipe::new);

	public static final RecipeSerializer<SculkDiscRecipe> SERIALIZER =
			new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	private final Optional<Ingredient> template;
	private final Ingredient base;
	private final Optional<Ingredient> addition;
	private final ItemStackTemplate result;

	public SculkDiscRecipe(Recipe.CommonInfo commonInfo, Optional<Ingredient> template,
			Ingredient base, Optional<Ingredient> addition, ItemStackTemplate result) {
		super(commonInfo);
		this.template = template;
		this.base = base;
		this.addition = addition;
		this.result = result;
	}

	@Override
	public boolean matches(SmithingRecipeInput input, Level level) {
		return Ingredient.testOptionalIngredient(this.template, input.template())
				&& this.base.test(input.base())
				&& Ingredient.testOptionalIngredient(this.addition, input.addition())
				// ★ 关键：只有监守者掉落的催发体才算数。
				&& WardenCatalystProvenance.isMarked(input.addition());
	}

	@Override
	public ItemStack assemble(SmithingRecipeInput input) {
		// 保留钻石飞盘的全部组件（附魔 / 名字 / 耐久 / 药水残留）。
		return TransmuteRecipe.createWithOriginalComponents(this.result, input.base());
	}

	@Override
	protected PlacementInfo createPlacementInfo() {
		return PlacementInfo.createFromOptionals(List.of(
				this.template, Optional.of(this.base), this.addition));
	}

	@Override
	public List<RecipeDisplay> display() {
		return List.of(new SmithingRecipeDisplay(
				Ingredient.optionalIngredientToDisplay(this.template),
				this.base.display(),
				Ingredient.optionalIngredientToDisplay(this.addition),
				new SlotDisplay.ItemStackSlotDisplay(this.result),
				new SlotDisplay.ItemSlotDisplay(Items.SMITHING_TABLE)));
	}

	@Override
	public Optional<Ingredient> templateIngredient() {
		return this.template;
	}

	@Override
	public Ingredient baseIngredient() {
		return this.base;
	}

	@Override
	public Optional<Ingredient> additionIngredient() {
		return this.addition;
	}

	@Override
	public RecipeSerializer<SculkDiscRecipe> getSerializer() {
		return SERIALIZER;
	}
}
