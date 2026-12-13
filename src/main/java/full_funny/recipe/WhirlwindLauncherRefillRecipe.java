package full_funny.recipe;

import org.jspecify.annotations.Nullable;

import com.mojang.serialization.MapCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

import full_funny.entity.WhirlwindLauncherEntity;
import full_funny.init.FullFunnyModItems;
import full_funny.init.FullFunnyModRecipes;

/**
 * <b>★ 玩家要求：旋风发射器 + 风弹 ⇒ 旋风发射器（无序合成）</b>，
 * <b>保留所有原数据，只把「旋风不透明度」恢复到 100%</b>。
 *
 * <h3>为什么必须是「特殊配方」（{@link CustomRecipe}）而不是普通 shapeless JSON</h3>
 * 原版 {@code crafting_shapeless} 的产物在 JSON 里是写死的一个 {@code ItemStack}：
 * 合成时只会 {@code result.copy()}，<b>不会</b>看输入物品。而旋风发射器的全部状态
 * （朝向 / 轮廓色 / 绑定 / 不透明度 / 弹药）都写在输入物品的
 * {@code CUSTOM_DATA → full_funny:launcher} 里（见 {@link WhirlwindLauncherEntity#writeStateToItem}），
 * 用普通配方合成一次就会被清空。所以这里继承 {@link CustomRecipe}：
 * <ul>
 *   <li>{@link #matches} 只负责「格子里的东西对不对」；</li>
 *   <li>{@link #assemble} 在<b>服务端</b>拿输入物品的<b>副本</b>当产物，
 *       再把那一个键改掉 —— 其它键（{@code Facing}/{@code GlowColor}/{@code BoundOwner}/
 *       {@code Ammo}，以及物品上任何别的模组写的组件）原封不动。</li>
 * </ul>
 *
 * <h3>「无序」体现在哪</h3>
 * 本类完全不看 {@link CraftingInput#width()}/{@code height()} 与物品在格子里的位置，
 * 只数「有几件东西、分别是什么」—— 这就是无序合成的语义。
 * 要求恰好 <b>2</b> 件：1 台发射器 + 1 个风弹（多放东西不合成，避免误吞物品）。
 *
 * <h3>产物数量</h3>
 * 永远是 {@code 1}：{@link CustomRecipe} 的产物不参与「输入堆叠数 × 结果」的乘法，
 * 合成一次扣 1 台风弹发射器 + 1 个风弹、还 1 台（{@link WhirlwindLauncherEntity#withFullWindOpacity}
 * 里 {@code copyWithCount(1)}）。
 */
public class WhirlwindLauncherRefillRecipe extends CustomRecipe {

	/**
	 * 26.1.2：{@code CustomRecipe} 不再有 {@code (CraftingBookCategory)} 构造，{@code category()} 由基类
	 * 固定返回 {@link CraftingBookCategory#MISC}（与 1.21.1 那条 JSON 里的 {@code "category": "misc"} 等价）；
	 * 原来的 {@code SimpleCraftingRecipeSerializer} 已被删除，序列化器改成
	 * {@link RecipeSerializer} 这条 record 的「数据包 codec + 流 codec」组合。
	 * 配方本身无状态，所以做成单例（和原版 {@code RepairItemRecipe} 一样）。
	 */
	public static final WhirlwindLauncherRefillRecipe INSTANCE = new WhirlwindLauncherRefillRecipe();
	public static final MapCodec<WhirlwindLauncherRefillRecipe> MAP_CODEC = MapCodec.unit(INSTANCE);
	public static final StreamCodec<RegistryFriendlyByteBuf, WhirlwindLauncherRefillRecipe> STREAM_CODEC = StreamCodec.unit(INSTANCE);
	public static final RecipeSerializer<WhirlwindLauncherRefillRecipe> SERIALIZER = new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	private WhirlwindLauncherRefillRecipe() {
	}

	@Override
	public boolean matches(CraftingInput input, Level level) {
		return this.findLauncher(input) != null
				&& this.countItem(input, Items.WIND_CHARGE) == 1
				&& this.countNonEmpty(input) == 2;
	}

	@Override
	public ItemStack assemble(CraftingInput input) {
		ItemStack launcher = this.findLauncher(input);
		if (launcher == null) {
			return ItemStack.EMPTY;
		}
		return WhirlwindLauncherEntity.withFullWindOpacity(launcher);
	}

	// PORT-TODO(26.1.2 删除了 Recipe#canCraftInDimensions(int,int)：配方接口里已经没有「能不能摆在
	//   某个尺寸的合成格里」这个钩子。原来这里返回 width*height >= 2（工作台 3×3、玩家 2×2 都行，
	//   1×1 不行）。新 API 下这条约束自然成立 —— matches() 要求格子里恰好 2 件（1 台发射器 + 1 个风弹），
	//   1×1 的合成格根本装不下，所以行为等价；配方本身是 CustomRecipe（isSpecial + NOT_PLACEABLE），
	//   本来也不会出现在配方书里。) 

	@Override
	public RecipeSerializer<WhirlwindLauncherRefillRecipe> getSerializer() {
		return SERIALIZER;
	}

	/**
	 * 找出格子里的那台旋风发射器；<b>有两台就返回 {@code null}</b>（不合成）。
	 *
	 * <p>为什么「两台不合成」：产物只可能是 1 台，若允许两台一起放，玩家会以为
	 * 可以把两台「合并」成一台，实际却只消耗其中一台 —— 容易误操作。
	 */
	@Nullable
	private ItemStack findLauncher(CraftingInput input) {
		ItemStack found = null;
		for (int slot = 0; slot < input.size(); slot++) {
			ItemStack stack = input.getItem(slot);
			if (!stack.isEmpty() && stack.is(FullFunnyModItems.WHIRLWIND_LAUNCHER.get())) {
				if (found != null) {
					return null;
				}
				found = stack;
			}
		}
		return found;
	}

	private int countItem(CraftingInput input, Item item) {
		int count = 0;
		for (int slot = 0; slot < input.size(); slot++) {
			ItemStack stack = input.getItem(slot);
			if (!stack.isEmpty() && stack.is(item)) {
				count++;
			}
		}
		return count;
	}

	private int countNonEmpty(CraftingInput input) {
		int count = 0;
		for (int slot = 0; slot < input.size(); slot++) {
			if (!input.getItem(slot).isEmpty()) {
				count++;
			}
		}
		return count;
	}
}
