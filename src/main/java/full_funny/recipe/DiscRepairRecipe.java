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
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;

/**
 * <b>飞盘修补</b>（工作台无序）：1 枚飞盘 + 1 份修补材料 ⇒ 耐久修满的<b>同一枚</b>飞盘。
 *
 * <h3>为什么是 CustomRecipe</h3>
 * 普通 {@code crafting_shapeless} 的产物是 JSON 写死的栈，<b>不会</b>把输入飞盘的组件搬过来 ——
 * 附魔 / 命名 / 药水条目（{@code POTION_DISC}）会全丢。这里在 {@link #assemble} 里直接用
 * {@code input.copy()} 再加 {@code setDamageValue(0)}，整份组件补丁原样保留，只把耐久修满。
 *
 * <h3>参数化（每种飞盘一条配方，JEI 分别显示）</h3>
 * <ul>
 *   <li>{@code disc} —— 要修的飞盘（如 {@code full_funny:sculk_throwing_disc}）；</li>
 *   <li>{@code material} —— 对应修补材料（幽匿盘用回响碎片，普通盘用自身材质锭 / 宝石）。</li>
 * </ul>
 */
public class DiscRepairRecipe extends CustomRecipe {

	public static final MapCodec<DiscRepairRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			BuiltInRegistries.ITEM.holderByNameCodec().fieldOf("disc").forGetter(r -> r.disc),
			BuiltInRegistries.ITEM.holderByNameCodec().fieldOf("material").forGetter(r -> r.material)
	).apply(instance, DiscRepairRecipe::new));

	public static final StreamCodec<RegistryFriendlyByteBuf, DiscRepairRecipe> STREAM_CODEC =
			StreamCodec.composite(
					ByteBufCodecs.holderRegistry(Registries.ITEM), r -> r.disc,
					ByteBufCodecs.holderRegistry(Registries.ITEM), r -> r.material,
					DiscRepairRecipe::new);

	public static final RecipeSerializer<DiscRepairRecipe> SERIALIZER =
			new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	private final Holder<Item> disc;
	private final Holder<Item> material;

	public DiscRepairRecipe(Holder<Item> disc, Holder<Item> material) {
		this.disc = disc;
		this.material = material;
	}

	@Override
	public boolean matches(CraftingInput input, net.minecraft.world.level.Level level) {
		ItemStack disc = null;
		int materials = 0;
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getItem(i);
			if (stack.isEmpty()) {
				continue;
			}
			if (stack.is(this.disc)) {
				if (disc != null) {
					return false; // 只接受一枚飞盘
				}
				disc = stack;
			} else if (stack.is(this.material)) {
				materials++;
			} else {
				return false; // 夹带其它物品 ⇒ 不合成
			}
		}
		return disc != null && materials == 1;
	}

	@Override
	public ItemStack assemble(CraftingInput input) {
		ItemStack disc = null;
		for (int i = 0; i < input.size(); i++) {
			ItemStack stack = input.getItem(i);
			if (stack.is(this.disc)) {
				disc = stack;
				break;
			}
		}
		if (disc == null) {
			return ItemStack.EMPTY;
		}
		// 整份组件（附魔 / 名字 / 药水条目 / Lore）原样保留，只把耐久修满。
		ItemStack result = disc.copy();
		if (result.isDamageableItem()) {
			result.setDamageValue(0);
		}
		return result;
	}

	@Override
	public RecipeSerializer<? extends CustomRecipe> getSerializer() {
		return SERIALIZER;
	}
}
