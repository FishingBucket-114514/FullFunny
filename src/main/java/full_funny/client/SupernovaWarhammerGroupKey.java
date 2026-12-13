package full_funny.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
// 26.1.2：客户端 → 服务端发包从 PacketDistributor.sendToServer 拆到了
// net.neoforged.neoforge.client.network.ClientPacketDistributor（服务端那个类只剩发往客户端的重载）。
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import full_funny.FullFunnyMod;
import full_funny.item.SupernovaWarhammerItem;
import full_funny.network.SupernovaGroupActionMessage;

/**
 * 按 <b>G</b> 打开超新星巨锤的「分组设置」界面。
 *
 * <p>★ 玩家要求：这个界面原来靠<b>右击空气 / 右击方块</b>打开，现在改成按 G。
 * 右击不再弹界面；标组统一走「潜行 + 标组键」（{@link SupernovaWarhammerMarkKey}，
 * 默认就是鼠标右键），所以右键不会再误弹界面、
 * 也不会因为对着方块右键而打断放方块之类的操作。
 *
 * <p>为什么要走这个客户端轮询而不是 {@code InputEvent.Key}：
 * <ul>
 *   <li>键位是原版 {@link net.minecraft.client.KeyMapping}（{@link FullFunnyKeyMappings#OPEN_GROUPS}），
 *       玩家可以在「选项 → 控制」里改键；{@code consumeClick()} 是原版给「一次性动作」用的接口，
 *       自带「按下只算一次」的语义，不用自己维护上一个 tick 的按下状态。</li>
 *   <li>放在 {@link ClientTickEvent.Post}：这时本地玩家自己的 tick 已经跑完，
 *       不会和原版输入处理抢同一刻的状态。</li>
 * </ul>
 *
 * <p>界面真的由服务端权威数据打开：这里只发一个 {@code REQUEST}，
 * 服务端读玩家自己的分组列表再回包，客户端在 {@code SupernovaGroupsMessage}
 * 的 {@code open = true} 分支里 {@code setScreen}（见 {@code SupernovaGroupScreen}）。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerGroupKey {

	private SupernovaWarhammerGroupKey() {
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		Minecraft mc = Minecraft.getInstance();
		Player player = mc.player;

		// 没进世界 / 正在看别的界面：把这一下按键吃掉，免得回到游戏时突然弹窗
		// （原版在界面打开时也会往 KeyMapping 里记 click，攒着不清就会事后触发）。
		if (player == null || mc.level == null || mc.screen != null) {
			drain();
			return;
		}

		if (!FullFunnyKeyMappings.OPEN_GROUPS.consumeClick()) {
			return;
		}

		// 只有手（主手或副手）上拿着超新星巨锤才响应，避免这个键在别的场景误触。
		if (!isHoldingWarhammer(player)) {
			return;
		}

		ClientPacketDistributor.sendToServer(SupernovaGroupActionMessage.request());
	}

	private static boolean isHoldingWarhammer(Player player) {
		return player.getMainHandItem().getItem() instanceof SupernovaWarhammerItem
				|| player.getOffhandItem().getItem() instanceof SupernovaWarhammerItem;
	}

	/** 清掉积压的点击计数（只读不重建，键位实例是静态的）。 */
	private static void drain() {
		while (FullFunnyKeyMappings.OPEN_GROUPS.consumeClick()) {
			// 故意的空循环：把攒下的 click 全消费掉。
		}
	}
}
