package full_funny.util;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import full_funny.init.FullFunnyModDataComponents;
import full_funny.init.FullFunnyModItems;

/**
 * 「幽匿飞盘」的共用口径：形态、攻击累计次数。
 *
 * <h2>玩家定的规则</h2>
 * <ul>
 *   <li><b>每攻击 8 次，下一次攻击改为音波攻击</b>（由玩家朝目标发出，不再召唤监守者）；
 *       计数以「物品栏里的进度条」展示，
 *       满条且准星有可击中目标时下一次右键直接发音波并清零，否则仍按普通攻击扔出飞盘；</li>
 *   <li><b>潜行 + 右键</b>切换形态（图一 = 击杀带回额外经验，图二 = 触发幽匿蔓延）。</li>
 * </ul>
 *
 * <p><b>借用攻击已移除</b>：以前别的飞盘能借幽匿的黑暗 / 失明 / 静音 / 攒进度，
 * 现在只有幽匿飞盘本体生效；音波本来就只能本体放。
 *
 * <p>计数写在<b>飞行中的那一份物品栈</b>上，回手后自然带回玩家背包。
 */
public final class SculkDiscTraits {

	/**
	 * 「刚刚用 Ctrl+右键 切过形态」的玩家标记（UUID → 到期 tick）。
	 *
	 * <p>用途：`use()` 在服务端读不到 Ctrl 键状态，只能靠客户端告知。
	 * 客户端发切换包时顺手打标记，`use()` 见到标记就<b>不发射飞盘</b>，
	 * 避免「切形态的同时把盘子扔出去」。
	 */
	private static final java.util.Map<java.util.UUID, Long> TOGGLE_GUARD = new java.util.concurrent.ConcurrentHashMap<>();

	/** 标记宽度（刻）：覆盖这一次右键的 use() 调用足够。 */
	private static final long TOGGLE_GUARD_TICKS = 5L;

	public static void markToggleJustNow(net.minecraft.world.entity.player.Player player) {
		if (player == null) {
			return;
		}
		long now = player.level().getGameTime();
		TOGGLE_GUARD.put(player.getUUID(), now + TOGGLE_GUARD_TICKS);
	}

	/** 这个玩家刚刚是不是切过形态（是 ⇒ use() 应当跳过发射）。 */
	public static boolean toggledJustNow(net.minecraft.world.entity.player.Player player) {
		if (player == null) {
			return false;
		}
		Long until = TOGGLE_GUARD.get(player.getUUID());
		if (until == null) {
			return false;
		}
		if (player.level().getGameTime() > until) {
			TOGGLE_GUARD.remove(player.getUUID());
			return false;
		}
		return true;
	}


	/** 满条所需的命中次数（玩家指定 8）。 */
	public static final int MAX_ATTACKS = 8;

	private SculkDiscTraits() {
	}

	/** 这件物品是不是幽匿飞盘本体。 */
	public static boolean isSculkDisc(ItemStack stack) {
		return stack != null && !stack.isEmpty()
				&& stack.getItem() == FullFunnyModItems.SCULK_THROWING_DISC.get();
	}

	/** 当前累计攻击次数（0 ~ {@link #MAX_ATTACKS}）。 */
	public static int attacks(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return 0;
		}
		Integer value = stack.get(attacksType());
		return value == null ? 0 : Mth.clamp(value, 0, MAX_ATTACKS);
	}

	/** 写入攻击次数；0 直接移除组件，物品上不留多余数据。 */
	public static void setAttacks(ItemStack stack, int value) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		int clamped = Mth.clamp(value, 0, MAX_ATTACKS);
		if (clamped <= 0) {
			stack.remove(attacksType());
		} else {
			stack.set(attacksType(), clamped);
		}
	}

	/** 累计条是否已满（满条 ⇒ 下一次出手改为由玩家发出音波）。 */
	public static boolean isFull(ItemStack stack) {
		return attacks(stack) >= MAX_ATTACKS;
	}

	/** 是不是「幽匿蔓延」形态（图二）。缺省 / 明确写 false 都是「额外经验」形态（图一）。 */
	public static boolean isSpread(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		Boolean value = stack.get(spreadType());
		return value != null && value;
	}

	/** 切换 / 设置形态。false 时移除组件，让物品模型回到图一。 */
	public static void setSpread(ItemStack stack, boolean spread) {
		if (stack == null || stack.isEmpty()) {
			return;
		}
		if (spread) {
			stack.set(spreadType(), Boolean.TRUE);
		} else {
			stack.remove(spreadType());
		}
	}

	/**
	 * 改完幽匿飞盘之后调用：把这一格重新发给客户端。
	 *
	 * <p>直接改 {@code ItemStack} 组件<b>不会</b>自动同步（原版只在容器「内容变化」时发包），
	 * 不同步的话玩家看到的攻击进度条 / 形态贴图会一直是旧的。
	 */
	public static void syncSlot(ServerPlayer player, int slot) {
		if (player == null || slot < 0 || slot >= player.getInventory().getContainerSize()) {
			return;
		}
		player.connection.send(player.getInventory().createInventoryUpdatePacket(slot));
	}

	/** 幽匿飞盘物品本体（给配方 / 掉落判断用）。 */
	public static Item item() {
		return FullFunnyModItems.SCULK_THROWING_DISC.get();
	}

	private static DataComponentType<Integer> attacksType() {
		return FullFunnyModDataComponents.SCULK_ATTACKS.get();
	}

	private static DataComponentType<Boolean> spreadType() {
		return FullFunnyModDataComponents.SCULK_SPREAD.get();
	}
}
