package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.EventBusSubscriber;

import full_funny.FullFunnyMod;

/**
 * 飞盘收回时的客户端表现：<b>形变完全交给原版机制</b>。
 *
 * <p>原版「捡起掉落物」时，{@code ClientPacketListener} 会对收到那一格的物品栈调用
 * {@code ItemStack.setPopTime(5)}；随后 {@code Inventory.tick() → ItemStack.inventoryTick()}
 * 每刻递减；{@code Gui.extractSlot} 用 {@code pop} 算 {@code squeeze = 1 + pop/5}，做
 * 「横向压扁 1/squeeze、纵向拉长 (squeeze+1)/2、锚点在图标底部 (x+8, y+12)」的形变。
 *
 * <p>所以这里照抄原版：收到收回包时只对那一格 {@code setPopTime(5)}，
 * 让原版 HUD 自己画形变、自己逐刻恢复 —— 与原版拾取<b>一模一样</b>。
 *
 * <p>玩家要求：<b>不挥手</b>、<b>不播拾取音效</b>。因此这里既没有 {@code player.swing}，
 * 也不自己画任何东西，只设置 popTime。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class DiscReturnClient {

	private DiscReturnClient() {
	}

	/**
	 * 飞盘回到背包：给那一格设 popTime，触发原版的拾取形变。
	 *
	 * @param handOrdinal 保留参数（原来是挥手用；现按玩家要求取消挥手，不再使用）
	 * @param slot        飞盘放回的背包槽；副手 / 无效槽跳过
	 */
	public static void onReturned(int handOrdinal, int slot) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null) {
			return;
		}
		// 副手槽（40）不在 Inventory.tick() 遍历的 items(0~35) 里，popTime 不会递减、
		// 形变会卡住不恢复；而原版捡起掉落物也只对热键栏设 popTime —— 副手跳过，口径一致。
		if (slot < 0 || slot >= Inventory.INVENTORY_SIZE) {
			return;
		}
		ItemStack stack = player.getInventory().getItem(slot);
		if (!stack.isEmpty()) {
			stack.setPopTime(5);
		}
	}
}
