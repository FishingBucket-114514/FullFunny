package full_funny.client;

import com.mojang.blaze3d.platform.InputConstants;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.network.OrbitToggleMessage;
import full_funny.util.DiscOrbit;

/**
 * <b>手持时的跟随形态手势：Shift + Ctrl + 右键。</b>
 *
 * <p>玩家最新要求：「所有带忠诚附魔的三叉戟、飞盘切换跟随形态改为 Shift+Ctrl+右键」。
 * 飞盘、重盘、幽匿盘、三叉戟全部走这一条，判断口径统一为 {@link DiscOrbit#canOrbit}。
 *
 * <p>为什么必须在客户端拦：Ctrl 是纯客户端键位状态，<b>不会同步到服务端</b>，
 * 服务端物品的 {@code use()} 根本读不到。这里把<b>背包槽号</b>发给服务端
 * （{@link OrbitToggleMessage}）；能否部署 / 收回由服务端按那一格的真实物品栈重新判定。
 *
 * <p>为什么分成两个事件：
 * <ul>
 *   <li>{@link InputEvent.MouseButton.Pre} —— <b>一次物理按压只来一次</b>，在这里发切换包；
 *       不像 {@code startUseItem} 那样按住不放每 4 刻重复一次，否则会疯狂来回切；</li>
 *   <li>{@link InputEvent.InteractionKeyMappingTriggered} —— 在方块 / 实体交互之前取消这次右键，
 *       保证准星对着箱子、狼、村民时也不会变成「用方块 / 喂食 / 把飞盘扔出去」。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class OrbitGestureClient {

	private OrbitGestureClient() {
	}

	/** 物理右键按下：确定要切的那一格，发一次切换请求。 */
	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onMouseButton(InputEvent.MouseButton.Pre event) {
		if (event.getAction() != GLFW.GLFW_PRESS
				|| event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT
				|| !ctrlDown() || !shiftDown()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		Player player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.screen != null || player.isSpectator()) {
			return;
		}
		int slot = orbitSlot(player);
		if (slot < 0) {
			return;
		}
		// 吞掉同一刻可能到达服务端的 use()，别把刚切完的飞盘 / 三叉戟扔出去。
		DiscOrbit.markToggleJustNow(player);
		ClientPacketDistributor.sendToServer(new OrbitToggleMessage(slot));
	}

	/** 交互入口：取消这次右键，交给上面的切换请求处理。 */
	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		// ★ 玩家要求：手持跟随状态的物品时，左键生物按「点的是谁」分两条：
		//   ① 点<b>已经标着</b>的那一只 ⇒ <b>取消标记</b>；
		//   ② 点<b>别的</b>生物 ⇒ 仍然是<b>把它设成攻击目标</b>，跟随物立刻扑向它。
		//   两种都不结算近战伤害。只拦「准星指着实体」的左键，挖掘方块照常；
		//   服务端还有 {@code OrbitAttackGuard}（AttackEntityEvent）兜底。
		if (event.isAttack()) {
			Minecraft minecraft = Minecraft.getInstance();
			Player player = minecraft.player;
			if (player != null && minecraft.level != null && minecraft.screen == null
					&& followingItem(player.getMainHandItem())
					&& minecraft.hitResult instanceof net.minecraft.world.phys.EntityHitResult entityHit
					&& entityHit.getEntity() instanceof net.minecraft.world.entity.LivingEntity living) {
				event.setSwingHand(false);
				event.setCanceled(true);
				// ① 已经标着的那一只 ⇒ 取消标记（并抑制它，别让飞盘下一刻又锁回来）。
				if (DiscTargetClient.cancelMarkFromLeftClick(living)) {
					return;
				}
				// ② 其它生物 ⇒ 点名成攻击目标（范围外 / 友军会被拒，攻击照样取消）。
				DiscTargetClient.markFromLeftClick(living);
			}
			return;
		}

		// ★ 玩家要求：手持「正在跟随的三叉戟」时，普通右键不能挥动、也不能投掷。
		//   但准星对着方块 / 实体时放行 —— 箱子、工作台这类功能性方块要能正常交互
		//   （原版交互本身也会挥手，这正是玩家说的「右击功能性方块可以挥动」）。
		if (event.isUseItem() && !ctrlDown()) {
			Minecraft minecraft = Minecraft.getInstance();
			Player player = minecraft.player;
			if (player != null && minecraft.level != null && minecraft.screen == null
					&& (followingTrident(player.getMainHandItem())
							|| followingTrident(player.getOffhandItem()))
					&& minecraft.hitResult == null) {
				event.setSwingHand(false);
				event.setCanceled(true);
				return;
			}
		}

		if (!event.isUseItem() || !ctrlDown() || !shiftDown()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		Player player = minecraft.player;
		if (player == null || minecraft.level == null || minecraft.screen != null || player.isSpectator()) {
			return;
		}
		if (orbitSlot(player) < 0) {
			return;
		}
		event.setSwingHand(false);
		event.setCanceled(true);
	}

	/**
	 * 主手优先，其次副手 —— 与原版「主手用不了才试副手」的习惯一致。
	 *
	 * @return 背包槽号；手上没有可环绕物品时返回 -1
	 */
	private static int orbitSlot(Player player) {
		if (orbitable(player, player.getMainHandItem())) {
			return player.getInventory().getSelectedSlot();
		}
		if (orbitable(player, player.getOffhandItem())) {
			return Inventory.SLOT_OFFHAND;
		}
		return -1;
	}

	/** 带忠诚的飞盘 / 三叉戟，或已经在跟随中的那一枚。 */
	private static boolean orbitable(Player player, ItemStack stack) {
		return !stack.isEmpty() && (DiscOrbit.canOrbit(player, stack) || DiscOrbit.isDeployed(stack));
	}

	/** 手上这一件是不是「正在跟随的三叉戟」（只看部署组件 + 物品类型）。 */
	private static boolean followingTrident(ItemStack stack) {
		return stack.getItem() == net.minecraft.world.item.Items.TRIDENT && DiscOrbit.isDeployed(stack);
	}

	/** 手上这一件是不是「正在跟随的物品」（飞盘 / 三叉戟，只看部署组件）。 */
	private static boolean followingItem(ItemStack stack) {
		return !stack.isEmpty() && DiscOrbit.isDeployed(stack);
	}

	/** 左右 Ctrl 都算（26.1.2 里 {@code Screen.hasControlDown()} 已被移除）。 */
	static boolean ctrlDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
	}

	/** 左右 Shift 都算。 */
	static boolean shiftDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
	}
}
