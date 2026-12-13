package full_funny.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;

import org.lwjgl.glfw.GLFW;

import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;
import full_funny.network.DiscSeekModeMessage;
import full_funny.network.DiscThrowTimingMessage;
import full_funny.util.DiscOrbit;

/**
 * <b>手持忠诚飞盘 / 忠诚三叉戟时，{@code `} + 右键轮换索敌方式。</b>
 *
 * <p>玩家要求：切换的就是配置里「飞盘 → 主动索敌方式」那一项，顺序为
 * <b>我观看 → 我右键 → 对我索敌 → 我观看</b>，切换后屏幕底部提示
 * 「索敌方式：我观看 / 我右键 / 对我索敌」。
 *
 * <p>三个实现要点：
 * <ul>
 *   <li><b>只在按下的那一下切换</b>：用 {@link InputEvent.MouseButton.Pre}（一次物理按压只来一次），
 *       而不是 {@code startUseItem} —— 后者按住右键不放时每 4 刻就来一次，会疯狂轮换；</li>
 *   <li><b>吞掉这次右键</b>：{@link InputEvent.InteractionKeyMappingTriggered} 在最前面取消，
 *       否则会顺手把飞盘扔出去 / 收回、对村民开交易界面、给动物喂食；</li>
 *   <li><b>改配置 + 通知服务端</b>：索敌判定在服务端（{@code OrbitingDiscEntity#findTarget}），
 *       单人游戏两端共用一份 COMMON 配置，专用服务器则必须发包（见 {@link DiscSeekModeMessage}）。</li>
 * </ul>
 *
 * <p><b>同一个 {@code `} + 右键也可能是切「飞盘掷出时机」</b>：主手拿矛、副手拿飞盘时，
 * 轮换的是「造成伤害时 → 移速满足时 → 立刻掷出」，提示文本
 * 「飞盘掷出时机：%s」用和索敌提示相同的青色；这时飞盘不需要忠诚。
 *
 * <p>与另外两个手势的关系（都在右键上，必须分得清）：
 * <ul>
 *   <li>潜行 + 右键 = 点名 / 取消（{@code DiscTargetClient}）—— 本类<b>要求没按潜行</b>；</li>
 *   <li>Ctrl + Shift + 右键 = 切换跟随形态（{@code OrbitGestureClient}）—— 本类<b>要求没按 Ctrl</b>；</li>
 *   <li>{@code `} + 右键 = 换索敌方式（本类）。</li>
 * </ul>
 * 同时按住多个修饰键时按上面的优先级让位，不会有「一次右键触发两件事」。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class DiscSeekModeGestureClient {

	/** 提示文本：「索敌方式：%s」（%s = 我观看 / 我右键 / 对我索敌）。 */
	private static final String MESSAGE_KEY = "gui.full_funny.disc_seek_mode";

	/** 提示文本：「飞盘掷出时机：%s」（%s = 造成伤害时 / 移速满足时 / 立刻掷出）。 */
	private static final String MESSAGE_TIMING_KEY = "gui.full_funny.disc_throw_timing";

	private DiscSeekModeGestureClient() {
	}

	/**
	 * 物理右键按下：{@code `} 按着 + 手持忠诚飞盘 / 三叉戟 ⇒ 轮换一次索敌方式。
	 *
	 * <p>优先级最高：要在潜行右键点名、Ctrl+Shift 切换跟随形态之前判断，
	 * 但因为本类要求「没按潜行、没按 Ctrl」，三者天然互斥。
	 */
	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onMouseButton(InputEvent.MouseButton.Pre event) {
		if (event.getAction() != GLFW.GLFW_PRESS || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
			return;
		}
		LocalPlayer player = gesturePlayer();
		if (player == null) {
			return;
		}
		if (spearWithDisc(player)) {
			// ★ 主手矛 + 副手飞盘：同一个手势改为轮换飞盘的掷出时机。
			FullFunnyConfig.DiscThrowTiming timing = FullFunnyConfig.cycleDiscThrowTiming();
			ClientPacketDistributor.sendToServer(new DiscThrowTimingMessage(timing.ordinal()));
			player.sendOverlayMessage(Component.translatable(MESSAGE_TIMING_KEY,
					timing.getTranslatedName().copy().withStyle(ChatFormatting.AQUA)));
		} else {
			FullFunnyConfig.DiscSeekMode mode = FullFunnyConfig.cycleDiscSeekMode();
			// 专用服务器上服务端有自己的一份配置，必须显式同步过去（单人游戏两端共用，重复设置无害）。
			ClientPacketDistributor.sendToServer(new DiscSeekModeMessage(mode.ordinal()));
			player.sendOverlayMessage(Component.translatable(MESSAGE_KEY,
					mode.getTranslatedName().copy().withStyle(ChatFormatting.AQUA)));
		}
		// 和原版右键一样摆一下手，给玩家「这一下被认了」的反馈。
		player.swing(InteractionHand.MAIN_HAND);
	}

	/**
	 * 取消这次右键的其它效果（投掷 / 收回飞盘、村民交易、喂食、给马上鞍……）。
	 *
	 * <p>按住右键不放时本事件每 4 刻会重复进来，但这里<b>只取消、不轮换</b>，
	 * 所以不会连续切换。
	 */
	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isUseItem() || gesturePlayer() == null) {
			return;
		}
		// 手已经在 MouseButton.Pre 里摆过，别再让原版挥一次。
		event.setSwingHand(false);
		event.setCanceled(true);
	}

	/**
	 * 这个手势此刻成不成立；成立就返回本地玩家，否则 {@code null}。
	 *
	 * <p>条件：没开界面、不是旁观者、{@code `} 按着、<b>没按潜行也没按 Ctrl</b>，
	 * 并且满足下面两种持有方式之一：
	 * <ul>
	 *   <li><b>主手矛 + 副手飞盘</b>：轮换「飞盘掷出时机」（飞盘不需要忠诚）；</li>
	 *   <li>主手或副手拿着<b>带忠诚</b>的飞盘 / 三叉戟：轮换索敌方式
	 *       （口径与跟随形态一致，见 {@link DiscOrbit#canOrbit}）。</li>
	 * </ul>
	 */
	private static LocalPlayer gesturePlayer() {
		if (!modifierDown()) {
			return null;
		}
		// 让位给「潜行右键点名」与「Ctrl+Shift 右键切换跟随形态」。
		if (OrbitGestureClient.ctrlDown() || OrbitGestureClient.shiftDown()) {
			return null;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.screen != null || player.isSpectator()) {
			return null;
		}
		if (spearWithDisc(player)) {
			return player;
		}
		return holdsLoyalOrbiter(player) ? player : null;
	}

	/** 是不是「主手矛 + 副手飞盘」：这一种持有方式下 {@code `} + 右键切换掷出时机。 */
	private static boolean spearWithDisc(Player player) {
		return player.getMainHandItem().is(ItemTags.SPEARS)
				&& player.getOffhandItem().getItem() instanceof ThrowingDiscItem;
	}

	/** 主手或副手是不是「带忠诚的飞盘 / 三叉戟」（重盘也算，{@code canOrbit} 已覆盖）。 */
	private static boolean holdsLoyalOrbiter(Player player) {
		return DiscOrbit.canOrbit(player, player.getMainHandItem())
				|| DiscOrbit.canOrbit(player, player.getOffhandItem());
	}

	/**
	 * {@code `} 此刻是否按着。
	 *
	 * <p>和 {@code FullFunnyZoom#zoomKeyHeld} 同样的两道判断：先看键位状态，再兜底查 GLFW
	 * 的物理键状态 —— 开过聊天框之后原版会把所有键位强制置为「松开」，
	 * 而物理键还按着时 GLFW 不会补发按下事件，只看 {@code isDown()} 会漏判。
	 */
	private static boolean modifierDown() {
		KeyMapping key = FullFunnyKeyMappings.CYCLE_SEEK_MODE;
		if (key.isDown()) {
			return true;
		}
		InputConstants.Key bound = key.getKey();
		if (bound.getType() != InputConstants.Type.KEYSYM) {
			return false;
		}
		Window window = Minecraft.getInstance().getWindow();
		return window != null && InputConstants.isKeyDown(window, bound.getValue());
	}
}
