package full_funny.client;

import com.mojang.blaze3d.platform.InputConstants;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import full_funny.FullFunnyMod;
import full_funny.item.SculkThrowingDiscItem;
import full_funny.util.SculkBarDisplay;

/**
 * <b>幽匿飞盘：Ctrl + 右键切换那条小条显示「攻击累计次数」还是「耐久」。</b>
 *
 * <p>玩家最新指定（三套手势互不重叠）：
 * <ol>
 *   <li><b>物品栏 / 箱子界面里 Ctrl + 右键</b> ⇒ 切换「攻击累计条 / 耐久条」显示
 *       （{@link ScreenEvent.MouseButtonPressed.Pre}，纯客户端观感，见 {@link SculkBarDisplay}）；</li>
 *   <li><b>拿在手里时 Ctrl + 右键</b> ⇒ 切换幽匿盘的「击杀效果」形态；
 *       准星对着方块 / 生物也一样（{@link InputEvent.InteractionKeyMappingTriggered} 先取消交互，
 *       再由 {@link InputEvent.MouseButton.Pre} 发一次切换包）；</li>
 *   <li><b>Shift + Ctrl + 右键</b> ⇒ 跟随形态，交给 {@link OrbitGestureClient}，这里全部让路。</li>
 * </ol>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SculkBarClientEvents {

	private SculkBarClientEvents() {
	}

	@SubscribeEvent
	public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
		// ★ 只认「Ctrl 但不带 Shift」：Shift+Ctrl 是飞盘 / 三叉戟的跟随形态
		//   （见 {@link OrbitInventoryToggleClient}），不能被进度条抢走。
		if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT || !ctrlDown() || shiftDown()) {
			return;
		}
		if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) {
			return;
		}
		Slot slot = screen.getHoveredSlot();
		if (slot == null || !slot.hasItem()) {
			return;
		}
		if (!(slot.getItem().getItem() instanceof SculkThrowingDiscItem)) {
			return;
		}
		toggle(slot.getItem());
		// 取消这次右键：原版会拿它做「分堆 / 放一个」，那显然不是玩家想要的
		event.setCanceled(true);
	}

	/**
	 * <b>非 GUI 的 Ctrl + 右键 ⇒ 切换「击杀效果」形态</b>。
	 *
	 * <p>鼠标右键在物理按压事件里发一次（按住不放不会每 4 刻重复切）；
	 * 使用键绑在键盘上的情况由 {@link #onInteractionKey} 补发。
	 * 两条路都可能在同一刻触发，所以统一走 {@link #claimSend()} 去重。
	 */
	@SubscribeEvent
	public static void onMouseButton(InputEvent.MouseButton.Pre event) {
		if (event.getAction() != GLFW.GLFW_PRESS
				|| event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT
				|| !ctrlDown() || shiftDown()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null || minecraft.level == null || minecraft.screen != null) {
			return;
		}
		int hand = sculkHand(minecraft);
		if (hand < 0 || !claimSend()) {
			return;
		}
		sendSpreadToggle(hand);
	}

	/**
	 * 非 GUI 的 Ctrl + 右键兜底：即使客户端没走 MouseButton（例如使用键绑在键盘上），
	 * 也发一次切形态包，并保证这一下不掷出飞盘。
	 */
	@SubscribeEvent
	public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
		if (!event.getLevel().isClientSide() || !ctrlDown() || shiftDown()) {
			return;
		}
		ItemStack stack = event.getItemStack();
		if (!(stack.getItem() instanceof SculkThrowingDiscItem) || !claimSend()) {
			return;
		}
		int hand = event.getHand() == net.minecraft.world.InteractionHand.OFF_HAND ? 1 : 0;
		sendSpreadToggle(hand);
		// 取消：不要把这一下当成「掷出飞盘」
		event.setCanceled(true);
	}

	/**
	 * 交互入口再拦一层：对着方块 / 生物按 Ctrl+右键时，原版会先走方块或实体交互，
	 * 可能已经把飞盘掷出去了。这里在 {@code startUseItem} 最前面取消，保证「Ctrl+右键」
	 * 无论准星对着什么，都只切形态。
	 *
	 * <p>如果这次按压还没有被 {@link #onMouseButton} 处理（键盘使用键），顺便在这里补发。
	 */
	@SubscribeEvent
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isUseItem() || !ctrlDown() || shiftDown()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null || minecraft.level == null || minecraft.screen != null) {
			return;
		}
		int hand = sculkHand(minecraft);
		if (hand < 0) {
			return;
		}
		if (claimSend()) {
			sendSpreadToggle(hand);
		}
		event.setSwingHand(false);
		event.setCanceled(true);
	}

	/** 主手幽匿盘返回 0，副手返回 1，都没有返回 -1。 */
	private static int sculkHand(Minecraft minecraft) {
		if (minecraft.player.getMainHandItem().getItem() instanceof SculkThrowingDiscItem) {
			return 0;
		}
		if (minecraft.player.getOffhandItem().getItem() instanceof SculkThrowingDiscItem) {
			return 1;
		}
		return -1;
	}

	private static void sendSpreadToggle(int hand) {
		ClientPacketDistributor.sendToServer(new full_funny.network.SculkSpreadToggleMessage(hand));
	}

	/**
	 * 去重：鼠标按压、{@code startUseItem}、物品交互三个入口都可能在同一刻触发。
	 *
	 * <p>按住右键时 {@code startUseItem} 每 4 刻触发一次 —— 冷却取 8 刻既能挡住重复，
	 * 又不会影响玩家正常地连续点击（两次点击间隔通常远大于 0.4 秒）。
	 */
	private static boolean claimSend() {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.level == null) {
			return false;
		}
		long now = minecraft.level.getGameTime();
		if (now - lastSpreadSendTick < SPREAD_SEND_COOLDOWN_TICKS) {
			return false;
		}
		lastSpreadSendTick = now;
		return true;
	}

	/** 上一次发送切形态包的游戏刻（客户端静态，只用于 {@link #claimSend()} 去重）。 */
	private static long lastSpreadSendTick = -1000L;

	/** 同一次按压的去重窗口（刻）。 */
	private static final long SPREAD_SEND_COOLDOWN_TICKS = 8L;

	/** 左右 Shift 都算。 */
	private static boolean shiftDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
	}

	/**
	 * <b>26.1.2 里 {@code Screen.hasControlDown()} 已被移除</b>，改成直接查键位状态（左右 Ctrl 都算）。
	 */
	private static boolean ctrlDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
	}

	/**
	 * 切换那条小条的显示（攻击累计次数 / 耐久）。
	 *
	 * <p>只切显示 + 一声按钮音（两种条音高不同，听感上能分辨切到了哪一条）。
	 * 玩家要求不再往动作栏打字，所以这里不写任何提示文本。
	 */
	private static void toggle(ItemStack stack) {
		boolean attacks = SculkBarDisplay.toggle();
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player != null) {
			minecraft.player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.6F, attacks ? 1.4F : 1.0F);
		}
	}
}
