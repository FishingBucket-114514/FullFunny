package full_funny.events;

import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;

import full_funny.FullFunnyMod;
import full_funny.util.WardenCatalystProvenance;

/**
 * <b>「监守者掉落的幽匿催发体」的完整来源链</b>（玩家要求）。
 *
 * <ol>
 *   <li><b>监守者死亡</b>：原版战利品表一定会掉 1 个幽匿催发体，这里把它换成带
 *       {@code full_funny:warden_sculk_catalyst} 组件的版本；如果战利品表被别的数据包改没了，
 *       就补一个，保证玩家总能拿到。</li>
 *   <li><b>放置</b>：物品上的 {@code minecraft:block_entity_data} 会在原版
 *       {@code BlockItem} 放置时自动写进方块实体（{@link WardenCatalystProvenance}）。</li>
 *   <li><b>破坏</b>：{@link BlockDropsEvent} 读到方块实体持久数据里的标记，
 *       把原版掉的普通催发体换回带组件的版本 —— 取出后仍然认。</li>
 *   <li><b>活塞搬运</b>：方块实体整体移动，{@code NeoForgeData} 跟着走，不需要额外处理。</li>
 *   <li><b>提示</b>：带标记的物品在 tooltip 里多一行说明，玩家能一眼分辨。</li>
 * </ol>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class WardenCatalystEvents {

	private WardenCatalystEvents() {
	}

	/** 监守者死亡：把原版掉落的幽匿催发体标成「来自监守者」。 */
	@SubscribeEvent
	public static void onWardenDrops(LivingDropsEvent event) {
		if (!(event.getEntity() instanceof Warden warden)) {
			return;
		}
		boolean found = false;
		for (ItemEntity drop : event.getDrops()) {
			ItemStack stack = drop.getItem();
			if (stack.is(Items.SCULK_CATALYST)) {
				drop.setItem(WardenCatalystProvenance.mark(stack));
				found = true;
			}
		}
		if (!found) {
			// 战利品表被数据包改掉时的兜底：监守者仍然给一枚可用于锻造的催发体。
			event.getDrops().add(new ItemEntity(warden.level(),
					warden.getX(), warden.getY(), warden.getZ(),
					WardenCatalystProvenance.markedCatalyst()));
		}
	}

	/** 挖掉「监守者催发体」方块：把普通掉落还原成带标记的物品。 */
	@SubscribeEvent
	public static void onBlockDrops(BlockDropsEvent event) {
		if (!event.getState().is(Blocks.SCULK_CATALYST)) {
			return;
		}
		BlockEntity blockEntity = event.getBlockEntity();
		if (!WardenCatalystProvenance.isMarkedBlock(blockEntity)) {
			return;
		}
		// 先清掉原版战利品表掉出来的普通催发体，再按原来的数量补回带标记的版本。
		int count = 0;
		for (ItemEntity drop : event.getDrops()) {
			if (drop.getItem().is(Items.SCULK_CATALYST)) {
				count += drop.getItem().getCount();
			}
		}
		event.getDrops().removeIf(drop -> drop.getItem().is(Items.SCULK_CATALYST));
		if (count <= 0) {
			count = 1;
		}
		ItemStack marked = WardenCatalystProvenance.mark(new ItemStack(Items.SCULK_CATALYST, count));
		event.getDrops().add(new ItemEntity(event.getLevel(),
				event.getPos().getX() + 0.5D,
				event.getPos().getY() + 0.5D,
				event.getPos().getZ() + 0.5D,
				marked));
	}

	/** 带标记的催发体在 tooltip 里多一行来源说明。 */
	@SubscribeEvent
	public static void onTooltip(ItemTooltipEvent event) {
		if (!WardenCatalystProvenance.isMarked(event.getItemStack())) {
			return;
		}
		// ★ 玩家要求：文字「由监守者掉落」，颜色比原来的亮青更暗、并加斜体。
		//   样式统一收在 WardenCatalystProvenance#tooltipLine()，JEI 配方页也调它。
		event.getToolTip().add(WardenCatalystProvenance.tooltipLine());
	}
}
