package full_funny.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import full_funny.FullFunnyMod;
import full_funny.util.EnderDiscTraits;

/**
 * <b>末影飞盘物品接触水或雨会持续掉耐久</b>（玩家要求：泡水、淋雨都扣）。
 *
 * <p>规则：<b>每 20 刻（1 秒）扣 1 点耐久</b>，覆盖四种物品形态：
 * <ol>
 *   <li><b>掉落物</b> —— {@link ItemEntity} 泡在水里或被雨淋；</li>
 *   <li><b>物品展示</b> —— {@link ItemFrame}（含荧光物品展示框）泡水或淋雨；</li>
 *   <li><b>玩家背包</b> —— 玩家本人泡水或淋雨（主背包 + 副手 + 盔甲槽）；</li>
 *   <li><b>容器</b> —— 玩家身边 4 格内、且<b>本身泡水或被雨淋</b>的容器方块实体。</li>
 * </ol>
 *
 * <p><b>创造模式 / 观察者（旁观）模式玩家不扣</b>：背包那一项按
 * {@code player.hasInfiniteMaterials()} 豁免；旁观者更是整个 tick 都不参与扫描（只看不碰世界）。
 * 掉落物 / 展示框 / 容器没有「主人」，只要接触水或雨就照常扣 —— 那是世界状态，不是玩家消耗。
 *
 * <h3>为什么按「实体 tick」而不是每刻扫全世界</h3>
 * <p>掉落物与展示框自己就在 tick，用 {@link EntityTickEvent.Post} 只处理「这一只」，
 * 复杂度与世界实体数同阶；容器只在玩家附近按秒扫一次（25×3×25 的一小片），代价可忽略。
 * 绝不每刻遍历全服容器。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class EnderDiscWaterDamage {

	/** 扣耐久的间隔（刻）：1 秒。 */
	private static final int INTERVAL_TICKS = 20;

	/** 扫容器的半径（格）。只覆盖玩家伸手可及的范围，避免全服遍历。 */
	private static final int CONTAINER_SCAN_RADIUS = 4;

	private EnderDiscWaterDamage() {
	}

	/** 掉落物 / 展示框：自己 tick，泡水或被雨淋就按秒扣。 */
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		if (!(event.getEntity().level() instanceof ServerLevel level)) {
			return;
		}
		if (level.getGameTime() % INTERVAL_TICKS != 0L) {
			return;
		}
		if (event.getEntity() instanceof ItemEntity item) {
			if (!isWet(level, item.blockPosition())) {
				return;
			}
			ItemStack stack = item.getItem();
			if (!EnderDiscTraits.isEnderDisc(stack)) {
				return;
			}
			// 掉耐久；耐久耗尽 => 物品直接消失（掉落物没有「碎掉」的实体形态）。
			if (!wearOne(level, stack, item.blockPosition())) {
				item.discard();
			}
			return;
		}
		if (event.getEntity() instanceof ItemFrame frame) {
			if (!isWet(level, frame.blockPosition())) {
				return;
			}
			ItemStack stack = frame.getItem();
			if (!EnderDiscTraits.isEnderDisc(stack)) {
				return;
			}
			// 展示框里的物品栈是直读的：扣完写回，耐久归零则清空（框还在）。
			if (!wearOne(level, stack, frame.blockPosition())) {
				frame.setItem(ItemStack.EMPTY);
			}
		}
	}

	/** 玩家背包 + 身边容器：按秒检查。 */
	@SubscribeEvent
	public static void onPlayerTick(PlayerTickEvent.Post event) {
		if (!(event.getEntity() instanceof Player player)) {
			return;
		}
		if (!(player.level() instanceof ServerLevel level)) {
			return;
		}
		// 观察者 / 旁观模式：只观察、不改世界，也不该被世界状态扣耐久。
		// 这条放在计时判断之前，旁观玩家连身边的容器都不要扫。
		if (player.isSpectator()) {
			return;
		}
		if (level.getGameTime() % INTERVAL_TICKS != 0L) {
			return;
		}
		// ---------- ① 玩家背包（创造模式豁免）----------
		if ((player.isInWater() || level.isRainingAt(player.blockPosition().above()))
				&& !player.hasInfiniteMaterials()) {
			Inventory inventory = player.getInventory();
			for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
				ItemStack stack = inventory.getItem(slot);
				if (!EnderDiscTraits.isEnderDisc(stack)) {
					continue;
				}
				if (!wearOne(level, stack, player.blockPosition())) {
					// 背包里的物品不存在「掉落物」形态：耐久耗尽直接销毁。
					inventory.setItem(slot, ItemStack.EMPTY);
				}
			}
		}
		// ---------- ② 身边泡水 / 淋雨的容器 ----------
		BlockPos origin = player.blockPosition();
		for (int dx = -CONTAINER_SCAN_RADIUS; dx <= CONTAINER_SCAN_RADIUS; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -CONTAINER_SCAN_RADIUS; dz <= CONTAINER_SCAN_RADIUS; dz++) {
					BlockPos pos = origin.offset(dx, dy, dz);
					// 容器本身必须泡水或被雨淋，否则「把箱子放在水下、里面塞盘」也算扣 —— 玩家没要求这个。
					if (isWet(level, pos)) {
						damageContainer(level, pos);
					}
				}
			}
		}
	}

	/**
	 * 这个位置是否正处于「水 / 雨」暴露状态：脚下有流体、头顶有流体，或正在下雨且头顶可见天空。
	 */
	private static boolean isWet(ServerLevel level, BlockPos pos) {
		return !level.getFluidState(pos).isEmpty()
				|| !level.getFluidState(pos.above()).isEmpty()
				|| level.isRainingAt(pos.above());
	}

	private static void damageContainer(ServerLevel level, BlockPos pos) {
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (!(blockEntity instanceof Container container)) {
			return;
		}
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (!EnderDiscTraits.isEnderDisc(stack)) {
				continue;
			}
			if (!wearOne(level, stack, pos)) {
				container.setItem(slot, ItemStack.EMPTY);
			}
		}
		container.setChanged();
	}

	/**
	 * 扣 1 点耐久。
	 *
	 * @return {@code false} 表示耐久已经耗尽（调用方负责销毁这一份物品）
	 */
	private static boolean wearOne(ServerLevel level, ItemStack stack, BlockPos pos) {
		if (stack.isEmpty() || !stack.isDamageableItem()) {
			return true;
		}
		int next = stack.getDamageValue() + 1;
		if (next >= stack.getMaxDamage()) {
			level.playSound(null, pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
					net.minecraft.sounds.SoundEvents.ITEM_BREAK.value(),
					net.minecraft.sounds.SoundSource.PLAYERS, 0.7F, 1.0F);
			return false;
		}
		stack.setDamageValue(next);
		return true;
	}
}
