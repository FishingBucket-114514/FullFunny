package full_funny.compat;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import full_funny.FullFunnyMod;
import full_funny.util.DiscOrbit;

/**
 * <b>三叉戟的忠诚环绕入口。</b>
 *
 * <p>切换手势（玩家最新要求）：<b>手持时 Shift + Ctrl + 右键</b>，与所有带忠诚附魔的
 * 飞盘完全统一（客户端拦截见 {@code OrbitGestureClient}）。物品栏内则是
 * <b>Shift + Ctrl + 右键那一格</b>（{@code OrbitInventoryToggleClient}）。
 *
 * <h3>为什么不给三叉戟留「潜行 + 右键」</h3>
 * <p>三叉戟的右键被原版 {@code TridentItem} 占着（蓄力投掷）。以前这里把
 * 「潜行 + 右键」拦下来当切换用，副作用是玩家想<b>潜行投掷</b>时扔不出去、
 * 反而被悄悄部署或收回 —— 所以这个手势已经撤掉，手持右键完全还给原版。
 *
 * <p>这里只剩一件事：<b>正在环绕的三叉戟，普通右键被吞掉</b>
 * （不收回、也不投掷）。切换 / 收回统一走 Shift+Ctrl+右键，避免和原版投掷打架；
 * 否则「右键点生物标记目标」会因为实体交互 PASS 而落到 {@code useItem}，
 * 把正在环绕的三叉戟投出去。
 *
 * <p>未环绕时 ⇒ 完全不拦截，原版投掷 / 近战（含潜行投掷）照旧。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class OrbitTridentHandler {

	private OrbitTridentHandler() {
	}

	@SubscribeEvent
	public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
		ItemStack stack = event.getItemStack();
		if (stack.getItem() != Items.TRIDENT || !DiscOrbit.isDeployed(stack)) {
			return;
		}
		// ★ 玩家最新要求：跟随形态下的普通右键只「吞掉」，不再直接收回。
		//   收回 / 再部署统一走 Shift+Ctrl+右键（{@code OrbitGestureClient}）。
		//   仍在服务端取消一次，避免实体交互 PASS 后落到 useItem 把三叉戟投出去。
		event.setCancellationResult(InteractionResult.SUCCESS);
		event.setCanceled(true);
	}

	/**
	 * <b>丢弃时先转回「未部署」状态再丢弃</b>（玩家要求）。
	 *
	 * <p>三叉戟是原版物品，改不了它的 {@code onDroppedByPlayer}，所以在
	 * {@link ItemTossEvent} 里补：掉出去的那一份立刻清掉 {@code full_funny:orbit_deployed}
	 * 组件（图标恢复成三叉戟），环绕体进收回动画后消失 —— 地上的物品不会带着「正在环绕」的身份。
	 */
	@SubscribeEvent
	public static void onToss(ItemTossEvent event) {
		if (!(event.getPlayer() instanceof ServerPlayer player)) {
			return;
		}
		ItemStack dropped = event.getEntity().getItem();
		if (dropped.getItem() == Items.TRIDENT && DiscOrbit.isDeployed(dropped)) {
			DiscOrbit.recall(player, dropped);
		}
	}
}
