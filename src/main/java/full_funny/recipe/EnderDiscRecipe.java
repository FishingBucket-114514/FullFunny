package full_funny.recipe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.TransmuteRecipe;
import net.minecraft.world.level.Level;

/**
 * <b>末影飞盘的工作台配方：4 颗末影珍珠（菱形）+ 1 枚铁飞盘 ⇒ 末影飞盘，并保留铁盘的全部属性。</b>
 *
 * <pre>
 *   空  珍珠  空
 *  珍珠 铁盘 珍珠
 *   空  珍珠  空
 * </pre>
 *
 * <h3>为什么不能直接用 {@code minecraft:crafting_shaped}</h3>
 * <p>原版形状配方的产物是 JSON 里写死的 {@link ItemStackTemplate}，{@code assemble()} 只做
 * {@code result.create()} —— <b>不会</b>把中间那枚铁飞盘的组件搬过来。于是用一把附了忠诚 /
 * 动能、改了名、磨过耐久的铁盘去合成，产物会变成一枚「崭新白板」末影盘，玩家要求「保留物品属性」
 * 就做不到。
 *
 * <p>所以这里继承 {@link ShapedRecipe}：<b>匹配（图案 / 摆放 / 配方书 / JEI 展示）全部沿用原版</b>，
 * 只把 {@link #assemble} 换成一个「以铁盘为基底」的版本 —— 复用原版下界合金升级同款的
 * {@link TransmuteRecipe#createWithOriginalComponents}，把基底那一份组件补丁
 * （附魔 / 自定义名字 / 耐久损伤 / 铁砧惩罚 / 药水残留 / Lore）原样搬到产物上。
 *
 * <h3>{@code preserve_from}</h3>
 * <p>JSON 里指明「从哪一种物品身上搬组件」。写成数据字段而不是写死铁盘，是为了万一以后
 * 别的飞盘也要「升级保留属性」时能直接复用同一个序列化器。
 */
public class EnderDiscRecipe extends ShapedRecipe {

	public static final MapCodec<EnderDiscRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			Recipe.CommonInfo.MAP_CODEC.forGetter(recipe -> recipe.commonInfo),
			CraftingRecipe.CraftingBookInfo.MAP_CODEC.forGetter(recipe -> recipe.bookInfo),
			ShapedRecipePattern.MAP_CODEC.forGetter(recipe -> recipe.pattern),
			ItemStackTemplate.CODEC.fieldOf("result").forGetter(recipe -> recipe.resultTemplate),
			BuiltInRegistries.ITEM.holderByNameCodec().fieldOf("preserve_from").forGetter(recipe -> recipe.preserveFrom)
	).apply(instance, EnderDiscRecipe::new));

	public static final StreamCodec<RegistryFriendlyByteBuf, EnderDiscRecipe> STREAM_CODEC =
			StreamCodec.composite(
					Recipe.CommonInfo.STREAM_CODEC, recipe -> recipe.commonInfo,
					CraftingRecipe.CraftingBookInfo.STREAM_CODEC, recipe -> recipe.bookInfo,
					ShapedRecipePattern.STREAM_CODEC, recipe -> recipe.pattern,
					ItemStackTemplate.STREAM_CODEC, recipe -> recipe.resultTemplate,
					ByteBufCodecs.holderRegistry(Registries.ITEM), recipe -> recipe.preserveFrom,
					EnderDiscRecipe::new);

	public static final RecipeSerializer<EnderDiscRecipe> SERIALIZER =
			new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	/** 产物模板（父类的 {@code result} 是私有的，这里自己留一份给 {@link #assemble} 用）。 */
	private final ItemStackTemplate resultTemplate;
	/** 组件来源：合成格里这一种物品的组件会被搬到产物上（本配方 = 铁飞盘）。 */
	private final Holder<Item> preserveFrom;

	public EnderDiscRecipe(Recipe.CommonInfo commonInfo, CraftingRecipe.CraftingBookInfo bookInfo,
			ShapedRecipePattern pattern, ItemStackTemplate result, Holder<Item> preserveFrom) {
		super(commonInfo, bookInfo, pattern, result);
		this.resultTemplate = result;
		this.preserveFrom = preserveFrom;
	}

	@Override
	public boolean matches(CraftingInput input, Level level) {
		return super.matches(input, level);
	}

	@Override
	public ItemStack assemble(CraftingInput input) {
		ItemStack base = this.findPreserveSource(input);
		if (base.isEmpty()) {
			// 图案里本来就要求放这一种物品；真找不到（理论上不会）就退回原版行为。
			return super.assemble(input);
		}
		// 整份组件补丁搬到产物上：附魔 / 名字 / 耐久损伤 / 铁砧惩罚 / 药水残留 / Lore 全保留。
		return TransmuteRecipe.createWithOriginalComponents(this.resultTemplate, base);
	}

	/** 合成格里那枚「组件来源」物品（铁飞盘）；没有则返回空栈。 */
	private ItemStack findPreserveSource(CraftingInput input) {
		for (int slot = 0; slot < input.size(); slot++) {
			ItemStack stack = input.getItem(slot);
			if (!stack.isEmpty() && stack.is(this.preserveFrom)) {
				return stack;
			}
		}
		return ItemStack.EMPTY;
	}

	@Override
	@SuppressWarnings("unchecked")
	public RecipeSerializer<ShapedRecipe> getSerializer() {
		// 父类把返回类型写成了 RecipeSerializer<ShapedRecipe>，而序列化器本身的泛型是自引用的
		// （T = 本类），Java 泛型不支持这种协变，只能在这里窄转一次。
		// T 的唯一作用就是「按本类型反序列化」，运行期完全安全。
		return (RecipeSerializer<ShapedRecipe>) (RecipeSerializer<?>) SERIALIZER;
	}
}
