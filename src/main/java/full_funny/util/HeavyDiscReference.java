package full_funny.util;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModItems;

/**
 * <b>「飞盘」标签 + 「重盘」本体判定。</b>
 *
 * <p>六种飞盘（铜 / 铁 / 金 / 钻石 / 下界合金 / 重盘）都进物品标签
 * {@code full_funny:throwing_discs}，用来判定「这件物品算不算飞盘」（tooltip / 射程指示器等）。
 *
 * <p><b>借用攻击已移除</b>：以前别的飞盘能借重盘的寻路 / 重击 / 附魔，现在只剩重盘本体
 * 走重盘寻路与重击（见 {@link full_funny.entity.ThrowingDiscEntity}）；其它飞盘各走自己的轨迹。
 */
public final class HeavyDiscReference {

	/** 飞盘标签：{@code data/full_funny/tags/item/throwing_discs.json}。 */
	public static final TagKey<Item> THROWING_DISCS = TagKey.create(Registries.ITEM,
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "throwing_discs"));

	private HeavyDiscReference() {
	}

	/** 这件物品算不算「飞盘」（重盘也在内）。标签在客户端也会同步，tooltip 那边同样能用。 */
	public static boolean isThrowingDisc(ItemStack stack) {
		return stack != null && !stack.isEmpty() && stack.is(THROWING_DISCS);
	}

	/** 是不是「重盘」本体。 */
	public static boolean isHeavyDisc(ItemStack stack) {
		return stack != null && !stack.isEmpty()
				&& stack.getItem() == FullFunnyModItems.MACE_THROWING_DISC.get();
	}
}
