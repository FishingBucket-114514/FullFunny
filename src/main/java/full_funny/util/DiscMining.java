package full_funny.util;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import org.jspecify.annotations.Nullable;

import full_funny.init.FullFunnyModItems;

/**
 * <b>飞盘在飞行途中挖方块</b>：挖掘等级、可破坏范围，以及「像玩家破坏时那样」结算掉落物
 * （玩家要求）。
 *
 * <h2>玩家规则</h2>
 * <pre>
 *   · 只能破坏硬度为 0 的方块（藤蔓 / 草 / 花 / 火把…）；
 *   · 破坏时掉「玩家空手挖它」的掉落物；
 *   · 飞盘有精准采集 ⇒ 带精准采集的效果（直接掉方块本体）；
 *   · 不同材质挖掘等级不同：
 *       末影飞盘 = 铁、幽匿飞盘 = 钻石、重盘 = 下界合金。
 * </pre>
 *
 * <p>★ 破坏范围<b>回调为「只挖硬度 0」</b>：中间试行过「硬度 0.5 + 冲击 0.5+0.5n」的
 * 动态阈值，玩家决定回退 —— 飞盘不该变成镐子。冲击的收益改回纯击退（见
 * {@code DiscEnchantments#flyingKnockbackBonus}），不再参与任何硬度计算。
 *
 * <h2>26.1.2 的「挖掘等级」是什么</h2>
 * <p>原版 1.21 之后已经取消了 {@code Tiers#getLevel()} 那种数字等级，改成<b>标签</b>：
 * 每个 {@code ToolMaterial} 自带一个 {@code incorrectBlocksForDrops} 标签，方块只要在这个
 * 标签里，用它来挖就<b>不掉东西</b>。所以这里也按标签实现 —— 「这个等级的盘挖这个方块掉不掉」
 * 与「同等级镐子挖它掉不掉」<b>完全等价</b>，不会出现自定义数字等级与原版脱节。
 *
 * <p>铜飞盘没有原版对应档案，取石级（正好落在铜 / 铁之间）。
 */
public final class DiscMining {

	/**
	 * 飞盘能破坏的方块硬度上限。
	 *
	 * <p>固定 {@code 0}：只有「徒手一碰就碎」的那一档（藤蔓 / 地衣 / 草 / 花 / 火把 / 雪片…）。
	 * 泥土 0.5、沙子 0.5、石头 1.5、木头 2.0 <b>都不挖</b> —— 飞盘不是镐子。
	 */
	private static final float BREAKABLE_HARDNESS = 0.0F;

	private DiscMining() {
	}

	/**
	 * 这枚飞盘的挖掘等级 —— 用「对应原版工具材质」的 {@code incorrectBlocksForDrops} 标签表示。
	 *
	 * @param stack 任意飞盘栈；空栈 / 认不出时退回石级（宁可挖不动高级矿，也不误挖）
	 */
	public static TagKey<Block> incorrectBlocksForDrops(ItemStack stack) {
		Item item = stack == null ? null : stack.getItem();
		if (item == null) {
			return BlockTags.INCORRECT_FOR_STONE_TOOL;
		}
		// ★ 玩家指定的三种特殊飞盘
		if (item == FullFunnyModItems.ENDER_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_IRON_TOOL;       // 末影 = 铁
		}
		if (item == FullFunnyModItems.SCULK_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_DIAMOND_TOOL;    // 幽匿 = 钻石
		}
		if (HeavyDiscReference.isHeavyDisc(stack)) {
			return BlockTags.INCORRECT_FOR_NETHERITE_TOOL;  // 重盘 = 下界合金
		}
		// ★ 其余按材质阶梯（与 DiscReach / 攻击伤害同向）：
		if (item == FullFunnyModItems.GOLDEN_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_GOLD_TOOL;
		}
		if (item == FullFunnyModItems.NETHERITE_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_NETHERITE_TOOL;
		}
		if (item == FullFunnyModItems.DIAMOND_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_DIAMOND_TOOL;
		}
		if (item == FullFunnyModItems.IRON_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_IRON_TOOL;
		}
		if (item == FullFunnyModItems.COPPER_THROWING_DISC.get()) {
			return BlockTags.INCORRECT_FOR_STONE_TOOL;      // 铜没有原版档案，取石级
		}
		return BlockTags.INCORRECT_FOR_STONE_TOOL;
	}

	/**
	 * 飞盘能不能挖掉这一格方块：硬度<b>正好是 0</b>，且不是不可破坏。
	 *
	 * <p>硬度 {@code -1} 是「不可破坏」（基岩 / 屏障 / 末地传送门框…），原版用它表示挖不动；
	 * {@code -1 <= 0} 是成立的，所以必须显式排除，否则飞盘试图去挖基岩。
	 */
	public static boolean canBreak(ServerLevel level, BlockPos pos, BlockState state) {
		if (state.isAir()) {
			return false;
		}
		float hardness = state.getDestroySpeed(level, pos);
		if (hardness < 0.0F) {
			return false;
		}
		return hardness <= BREAKABLE_HARDNESS;
	}

	/**
	 * 按「玩家挖掉它」的口径结算掉落物，并直接掉在地上。
	 *
	 * <p>做法是把一件<b>虚拟工具</b>交给原版
	 * {@link Block#getDrops(BlockState, ServerLevel, BlockPos, BlockEntity,
	 * net.minecraft.world.entity.Entity, net.minecraft.world.item.ItemInstance)}：
	 * 掉落表里所有 {@code match_tool} 之类判定都按这件工具算，于是「挖掉什么掉什么」自然成立，
	 * 不必为每种方块手写特例。
	 *
	 * <p>工具按飞盘挖掘等级挑同等级的<b>镐</b>：{@code requiresCorrectToolForDrops} 的方块
	 * （石头 / 矿）只有这样才会正常掉落，否则一件非工具会让它们一个都不掉，看起来像在吃方块。
	 * 有精准采集时给它加上 {@code silk_touch}，掉落表自己会改成掉方块本体。
	 *
	 * @param silkTouch 飞盘是否带精准采集
	 */
	public static void dropAsIfMined(ServerLevel level, BlockPos pos, BlockState state,
			@Nullable BlockEntity blockEntity, ItemStack discStack, boolean silkTouch) {
		ItemStack tool = virtualTool(level.registryAccess(), discStack, silkTouch);
		List<ItemStack> drops = Block.getDrops(state, level, pos, blockEntity, null, tool);
		for (ItemStack drop : drops) {
			if (!drop.isEmpty()) {
				Block.popResource(level, pos, drop);
			}
		}
	}

	/**
	 * 造一件「同等级工具」给掉落表用。
	 *
	 * <p>精准采集直接写 {@code enchantments} 组件，且<b>只用</b>精准采集一项 ——
	 * 掉落表不关心别的东西；注册表里取不到时优雅退化成不带附魔
	 * （总之不能因为缺附魔把方块本体变回去，只是少了精准采集效果）。
	 */
	private static ItemStack virtualTool(RegistryAccess registries, ItemStack discStack, boolean silkTouch) {
		TagKey<Block> tier = incorrectBlocksForDrops(discStack);
		Item pickaxe;
		if (tier == BlockTags.INCORRECT_FOR_NETHERITE_TOOL) {
			pickaxe = Items.NETHERITE_PICKAXE;
		} else if (tier == BlockTags.INCORRECT_FOR_DIAMOND_TOOL) {
			pickaxe = Items.DIAMOND_PICKAXE;
		} else if (tier == BlockTags.INCORRECT_FOR_IRON_TOOL) {
			pickaxe = Items.IRON_PICKAXE;
		} else if (tier == BlockTags.INCORRECT_FOR_GOLD_TOOL) {
			pickaxe = Items.GOLDEN_PICKAXE;
		} else {
			pickaxe = Items.STONE_PICKAXE;
		}
		ItemStack tool = new ItemStack(pickaxe);
		if (silkTouch && registries != null) {
			HolderLookup.RegistryLookup<Enchantment> lookup = registries.lookupOrThrow(Registries.ENCHANTMENT);
			lookup.get(Enchantments.SILK_TOUCH).ifPresent(silk -> {
				ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
				mutable.set(silk, 1);
				tool.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
			});
		}
		return tool;
	}

	/** 供调用方判断「这枚盘有没有精准采集」。 */
	public static boolean hasSilkTouch(RegistryAccess registries, ItemStack stack) {
		return DiscEnchantments.level(registries, stack, Enchantments.SILK_TOUCH) > 0;
	}
}
