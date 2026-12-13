package full_funny.init;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import full_funny.FullFunnyMod;
import full_funny.recipe.WhirlwindLauncherRefillRecipe;

/**
 * 本模组的<b>配方序列化器</b>注册表。
 *
 * <p>为什么需要它：玩家要求「旋风发射器 + 风弹 ⇒ 同一台发射器（保留所有原数据，只把旋风
 * 不透明度恢复到 100%）」。原版 {@code minecraft:crafting_shapeless} 的产物是 JSON 里写死的
 * 一个 {@link net.minecraft.world.item.ItemStack}，<b>不会</b>把输入物品的组件（自定义 NBT）
 * 搬到产物上 —— 想要「保留原数据」就只能写一个 {@link net.minecraft.world.item.crafting.CustomRecipe}
 * （服务端在合成时自己 {@code assemble()} 产物）。
 *
 * <p>注册方式与其它 {@code DeferredRegister} 一致，在 {@link FullFunnyMod} 的构造函数里
 * {@code REGISTRY.register(modEventBus)}。
 */
public final class FullFunnyModRecipes {

	private FullFunnyModRecipes() {
	}

	public static final DeferredRegister<RecipeSerializer<?>> REGISTRY =
			DeferredRegister.create(Registries.RECIPE_SERIALIZER, FullFunnyMod.MODID);

	/**
	 * 旋风发射器「补风」配方（{@code data/full_funny/recipe/whirlwind_launcher_refill.json}）。
	 *
	 * <p>26.1.2：{@code SimpleCraftingRecipeSerializer} 已被删除（原版特殊配方现在都用
	 * {@code new RecipeSerializer<>(MapCodec.unit(INSTANCE), StreamCodec.unit(INSTANCE))}，
	 * 见 {@code RepairItemRecipe}）。序列化器本体放在
	 * {@link WhirlwindLauncherRefillRecipe#SERIALIZER}，这里只负责注册。
	 * JSON 里的 {@code "category": "misc"} 字段仍然无害（{@code CustomRecipe#category()} 固定返回 MISC）。
	 */
	public static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<WhirlwindLauncherRefillRecipe>>
			WHIRLWIND_LAUNCHER_REFILL = REGISTRY.register("whirlwind_launcher_refill",
					() -> WhirlwindLauncherRefillRecipe.SERIALIZER);

	/**
	 * 幽匿飞盘配方（{@code data/full_funny/recipe/sculk_throwing_disc.json}）。
	 *
	 * <p>现在是<b>锻造台配方</b>（监守盔甲纹饰 + 钻石飞盘 + 监守者掉落的幽匿催发体）：
	 * 原版锻造转化只按物品比对，看不到「催发体是不是监守者掉的」，所以自己实现
	 * {@link full_funny.recipe.SculkDiscRecipe} 在 {@code matches} 里多查一道数据组件，
	 * 并用 {@code TransmuteRecipe#createWithOriginalComponents} 保留钻石飞盘的组件。
	 */
	public static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<full_funny.recipe.SculkDiscRecipe>>
			SCULK_DISC = REGISTRY.register("sculk_disc", () -> full_funny.recipe.SculkDiscRecipe.SERIALIZER);

	/**
	 * 药水飞盘配方（{@code data/full_funny/recipe/potion_disc.json}）。
	 *
	 * <p>玩家要求「飞盘 + 药水 ⇒ 药水飞盘，保留飞盘属性」，普通 shapeless 搬不动物品组件，
	 * 所以用 {@link full_funny.recipe.PotionDiscRecipe} 自己 assemble 出带
	 * {@code potion_disc} 数据组件的产物。
	 */
	public static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<full_funny.recipe.PotionDiscRecipe>>
			POTION_DISC = REGISTRY.register("potion_disc", () -> full_funny.recipe.PotionDiscRecipe.SERIALIZER);

	/**
	 * 飞盘修补配方（{@code data/full_funny/recipe/disc_repair_*.json}）。
	 *
	 * <p>1 枚飞盘 + 1 份对应材料 ⇒ 耐久修满、保留全部组件（附魔 / 药水条目 / 名字）。
	 * 普通盘用自身材质锭 / 宝石；幽匿盘用<b>回响碎片</b>（玩家要求，见
	 * {@code disc_repair_sculk_throwing_disc.json}）。参数化配方，每种需要修补的飞盘一条 JSON。
	 */
	public static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<full_funny.recipe.DiscRepairRecipe>>
			DISC_REPAIR = REGISTRY.register("disc_repair", () -> full_funny.recipe.DiscRepairRecipe.SERIALIZER);

	/**
	 * 末影飞盘配方（{@code data/full_funny/recipe/ender_throwing_disc.json}）。
	 *
	 * <p>玩家要求「4 颗末影珍珠菱形 + 铁飞盘 ⇒ 末影飞盘，保留物品属性」。
	 * 原版 {@code crafting_shaped} 的产物是写死的栈，搬不动中间那枚铁盘的附魔 / 名字 / 耐久，
	 * 所以用 {@link full_funny.recipe.EnderDiscRecipe}：图案匹配、配方书、JEI 展示全部沿用
	 * 原版形状配方，只有 {@code assemble()} 换成「以铁盘为基底」合并组件。
	 */
	public static final DeferredHolder<RecipeSerializer<?>, RecipeSerializer<full_funny.recipe.EnderDiscRecipe>>
			ENDER_DISC = REGISTRY.register("ender_disc", () -> full_funny.recipe.EnderDiscRecipe.SERIALIZER);
}
