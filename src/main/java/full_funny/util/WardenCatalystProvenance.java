package full_funny.util;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

import full_funny.init.FullFunnyModDataComponents;

/**
 * <b>「监守者掉落的幽匿催发体」的来源标记</b>。
 *
 * <p>玩家要求：幽匿飞盘只能用<b>监守者掉落</b>的幽匿催发体锻造；而且这枚催发体
 * <b>放到世界里再挖出来 / 被活塞搬运 / 重新放置</b>之后仍然要认得出。
 *
 * <h3>物品上的标记</h3>
 * <p>物品态用 {@link FullFunnyModDataComponents#WARDEN_SCULK_CATALYST} 布尔组件。
 * 数据组件会随物品存档 / 同步，箱子、掉落物、跨维度都丢不了。
 *
 * <h3>方块上的标记</h3>
 * <p>幽匿催发体是原版方块，不能为它加自定义 BlockEntity；但 26.1.2 的
 * {@link BlockEntity#getPersistentData()}（NeoForge）会把数据存进方块的 {@code NeoForgeData}
 * 子标签，并随方块实体一起保存。于是：
 * <ul>
 *   <li>放置时把 {@link #BLOCK_KEY} 写进方块实体持久数据；</li>
 *   <li>破坏时 {@code WardenCatalystEvents#onBlockDrops} 读它并还原成带组件的掉落物；</li>
 *   <li>活塞搬运时方块实体整体搬家，持久数据跟着走，不需要额外处理。</li>
 * </ul>
 *
 * <p>为了让「放置」这一步自动生效，物品上还附带一份
 * {@link DataComponents#BLOCK_ENTITY_DATA}：原版 {@code BlockItem} 在放置后会把它
 * 写进方块实体 —— 这样无论玩家手动放、发射器放，还是别的模组帮忙放，标记都不会漏。
 */
public final class WardenCatalystProvenance {

	/** 方块实体持久数据里的键：{@code true} = 这一格催发体来自监守者。 */
	public static final String BLOCK_KEY = "full_funny_warden_catalyst";

	/** NeoForge 保存 {@link BlockEntity#getPersistentData()} 用的根键。 */
	private static final String NEOFORGE_DATA_KEY = "NeoForgeData";

	private WardenCatalystProvenance() {
	}

	/** 这一枚物品是不是「监守者掉落的幽匿催发体」。 */
	public static boolean isMarked(ItemStack stack) {
		return !stack.isEmpty()
				&& stack.is(Items.SCULK_CATALYST)
				&& stack.getOrDefault(FullFunnyModDataComponents.WARDEN_SCULK_CATALYST.get(), false);
	}

	/**
	 * 把一枚（普通）幽匿催发体标成「来自监守者」：写组件，并附上放置时会被原版
	 * {@code BlockItem} 自动写进方块实体的 {@code BLOCK_ENTITY_DATA}。
	 *
	 * @return 同一枚物品（直接修改并返回），方便链式调用
	 */
	public static ItemStack mark(ItemStack stack) {
		stack.set(FullFunnyModDataComponents.WARDEN_SCULK_CATALYST.get(), true);
		CompoundTag payload = new CompoundTag();
		payload.putBoolean(BLOCK_KEY, true);
		CompoundTag root = new CompoundTag();
		root.put(NEOFORGE_DATA_KEY, payload);
		// 泛型显式写成 BlockEntityType<?>，与 DataComponents.BLOCK_ENTITY_DATA 的声明一致。
		stack.set(DataComponents.BLOCK_ENTITY_DATA,
				TypedEntityData.<BlockEntityType<?>>of(BlockEntityType.SCULK_CATALYST, root));
		return stack;
	}

	/** 新建一枚带标记的幽匿催发体（数量 1）。 */
	public static ItemStack markedCatalyst() {
		return mark(new ItemStack(Items.SCULK_CATALYST));
	}

	/**
	 * 共用的提示行 —— <b>「由监守者掉落」</b>（暗青 + 斜体）。
	 *
	 * <p>物品 tooltip（{@code WardenCatalystEvents#onTooltip}）与 JEI 锻造配方页
	 * （{@code SculkCatalystTooltipDecorator}）都调这里，保证两处的<b>文字、颜色、斜体
	 * 完全一致</b>（玩家要求「字体格式保持一致」）—— 只改这一处就两端同步。
	 */
	public static MutableComponent tooltipLine() {
		return Component.translatable("tooltip.full_funny.warden_sculk_catalyst")
				.withStyle(Style.EMPTY
						.withColor(TextColor.fromRgb(0x3C6A70))
						.withItalic(true));
	}

	/** 这一格方块的持久数据里有没有「来自监守者」标记。 */
	public static boolean isMarkedBlock(BlockEntity blockEntity) {
		return blockEntity != null
				&& blockEntity.getPersistentData().getBoolean(BLOCK_KEY).orElse(false);
	}
}
