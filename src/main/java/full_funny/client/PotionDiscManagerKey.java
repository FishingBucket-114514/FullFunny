package full_funny.client;

import com.mojang.blaze3d.platform.InputConstants;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.init.FullFunnyModDataComponents;
import full_funny.network.PotionDiscActionMessage;
import full_funny.potion.PotionDiscData;

/**
 * <b>Tab + Shift + 右键</b>：手持带药水的飞盘时打开「药水配置」界面。
 *
 * <p>玩家要求把打开方式从 Shift + ` + 右键改为 Tab + Shift + 右键，
 * 与 {@code `} + 右键（换索敌方式）彻底分开。因为飞盘右键本来可能被拿去投掷 / 收回，
 * 这里在 {@link InputEvent.InteractionKeyMappingTriggered} 里吞掉这次右键。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class PotionDiscManagerKey {

	private PotionDiscManagerKey() {
	}

	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onMouseButton(InputEvent.MouseButton.Pre event) {
		if (event.getAction() != GLFW.GLFW_PRESS || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
			return;
		}
		LocalPlayer player = gesturePlayer();
		if (player == null) {
			return;
		}
		boolean offhand = !hasPotionDisc(player.getMainHandItem()) && hasPotionDisc(player.getOffhandItem());
		ClientPacketDistributor.sendToServer(PotionDiscActionMessage.request(offhand));
		player.swing(InteractionHand.MAIN_HAND);
	}

	@SubscribeEvent(priority = EventPriority.HIGHEST)
	public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
		if (!event.isUseItem() || gesturePlayer() == null) {
			return;
		}
		event.setSwingHand(false);
		event.setCanceled(true);
	}

	/** 条件：没开界面、非旁观、Tab 按着、Shift 按着、手里拿着带药水数据的飞盘。 */
	private static LocalPlayer gesturePlayer() {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null || mc.screen != null || player.isSpectator()) {
			return null;
		}
		if (!tabDown() || !OrbitGestureClient.shiftDown()) {
			return null;
		}
		return hasPotionDisc(player.getMainHandItem()) || hasPotionDisc(player.getOffhandItem()) ? player : null;
	}

	/** 26.1.2：直接查键位状态，Tab 按住才算（左右 Shift 都认，见 OrbitGestureClient）。 */
	static boolean tabDown() {
		return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), GLFW.GLFW_KEY_TAB);
	}

	private static boolean hasPotionDisc(ItemStack stack) {
		if (stack.isEmpty()) {
			return false;
		}
		PotionDiscData data = stack.get(FullFunnyModDataComponents.POTION_DISC.get());
		return data != null && !data.entries().isEmpty();
	}
}
