package full_funny.client;

import com.mojang.blaze3d.platform.InputConstants;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.network.OrbitToggleMessage;
import full_funny.util.DiscOrbit;

/**
 * <b>飞盘 / 三叉戟的环绕形态：在物品栏里 <u>Shift + Ctrl + 右键</u>那一格。</b>
 *
 * <p>玩家最新要求：<b>所有带忠诚附魔的三叉戟与飞盘</b>都用同一个手势切换跟随形态
 * （手持时也是 Shift+Ctrl+右键，见 {@link OrbitGestureClient}）。
 * 物品栏里的 Ctrl+右键已经被幽匿飞盘的「进度条 / 耐久条」占用，
 * 所以跟随形态统一再叠一个 Shift，两套手势互不重叠。
 *
 * <p>为什么不做在服务端：物品栏点击是纯客户端界面事件，服务端根本看不见「你按着 Ctrl
 * 点了哪一格」。这里只把<b>槽号</b>发过去（{@link OrbitToggleMessage}），
 * 忠诚、点数、能否部署全部由服务端按那一格的真实物品栈重新判定 —— 客户端不传任何可信数据。
 *
 * <p>与 {@link SculkBarClientEvents} 的分工：
 * <ul>
 *   <li>物品栏内 <b>Ctrl + 右键</b>（不带 Shift）⇒ 幽匿飞盘的进度条显示；</li>
 *   <li>物品栏内 <b>Shift + Ctrl + 右键</b> ⇒ 飞盘 / 三叉戟的跟随形态。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class OrbitInventoryToggleClient {

	private OrbitInventoryToggleClient() {
	}

	@SubscribeEvent
	public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
		if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT || !ctrlDown() || !shiftDown()) {
			return;
		}
		if (!(event.getScreen() instanceof AbstractContainerScreen<?> screen)) {
			return;
		}
		Player player = Minecraft.getInstance().player;
		if (player == null) {
			return;
		}
		// ★ 不能用 screen.getHoveredSlot()：Pre 事件在 Screen.mouseClicked 入口触发，
		//   那时 hoveredSlot 字段还是上一帧渲染留下的值（可能为 null 或指向别的槽），
		//   导致「鼠标移过去马上点」时切换不生效。这里用事件自带的鼠标坐标自己命中测试，
		//   等价于原版 getHoveredSlot(x, y)：遍历激活槽位，看坐标是否落在 16×16 区域内。
		Slot slot = slotUnderMouse(screen, event.getMouseX(), event.getMouseY());
		if (slot == null || !slot.hasItem()) {
			return;
		}
		// ★ 只认玩家自己背包里的格子：箱子 / 熔炉的槽号和「背包槽号」不是一套，
		//   拿箱子格子的编号去请求切换，服务端会读到另一件物品。
		if (slot.container != player.getInventory()) {
			return;
		}
		ItemStack stack = slot.getItem();
		// ★ 带忠诚附魔的飞盘（含重盘 / 幽匿盘）/ 三叉戟，或已经在环绕中的那一枚。
		if (!DiscOrbit.canOrbit(player, stack) && !DiscOrbit.isDeployed(stack)) {
			return;
		}
		// ★ 不能直接用 slot.getContainerSlot()：创造模式物品栏里它和
		//   player.getInventory() 的索引不是一套（会出现 43 这种越界值），
		//   服务端执行 getItem(43) 直接被判越界，切换永远不生效。
		//   这里改成在玩家背包里按「同一份物品栈」反查真实索引，查不到就发 -1，
		//   由服务端自己在背包里找那枚可环绕的物品。
		int invSlot = findInventoryIndex(player, slot);
		ClientPacketDistributor.sendToServer(new OrbitToggleMessage(invSlot));
		// 取消这次右键：否则原版会把它当成「拿一半 / 放一个」。
		event.setCanceled(true);
	}

	/**
	 * 用鼠标坐标命中测试槽位（原版 {@code AbstractContainerScreen#getHoveredSlot(x, y)} 的等价实现）。
	 *
	 * <p>槽位在屏幕上的矩形是 {@code [x, x+16) × [y, y+16)}（含 GUI 左上角偏移）。
	 */
	/**
	 * 在玩家背包里找出与 {@code slot} 同一格物品的真实索引。
	 *
	 * <p>菜单槽位编号和背包索引不是一回事（尤其创造模式物品栏 / 箱子界面），
	 * 所以直接用坐标命中的那个 Slot 去 <b>反查</b>背包里内容完全一致的一格；
	 * 优先按「同一个 ItemStack 实例」比对，再退化成按内容比对。
	 *
	 * @return 背包索引；找不到返回 -1（让服务端自己找）
	 */
	private static int findInventoryIndex(Player player, Slot slot) {
		ItemStack target = slot.getItem();
		if (target.isEmpty()) {
			return -1;
		}
		var inventory = player.getInventory();
		// 1) 同一个实例最可靠
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			if (inventory.getItem(i) == target) {
				return i;
			}
		}
		// 2) 退化成内容比较（同物品 + 同数量 + 同组件）
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack candidate = inventory.getItem(i);
			if (!candidate.isEmpty() && ItemStack.isSameItemSameComponents(candidate, target)) {
				return i;
			}
		}
		return -1;
	}

	private static Slot slotUnderMouse(AbstractContainerScreen<?> screen, double mouseX, double mouseY) {
		if (!(screen.getMenu() instanceof net.minecraft.world.inventory.AbstractContainerMenu menu)) {
			return null;
		}
		for (Slot slot : menu.slots) {
			if (!slot.isActive()) {
				continue;
			}
			double sx = screen.getLeftPos() + slot.x;
			double sy = screen.getTopPos() + slot.y;
			if (mouseX >= sx && mouseX < sx + 16.0D && mouseY >= sy && mouseY < sy + 16.0D) {
				return slot;
			}
		}
		return null;
	}

	/** 26.1.2 里 {@code Screen.hasControlDown()} 已被移除，直接查键位状态（左右 Ctrl 都算）。 */
	private static boolean ctrlDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL);
	}

	/** 左右 Shift 都算。 */
	private static boolean shiftDown() {
		com.mojang.blaze3d.platform.Window window = Minecraft.getInstance().getWindow();
		return InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SHIFT)
				|| InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SHIFT);
	}
}
