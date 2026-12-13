package full_funny.events;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import full_funny.FullFunnyMod;
import full_funny.util.LoyaltyUnlockTracker;

/**
 * 每 20 刻扫描一次在线玩家，检测「首次获得忠诚飞盘 / 三叉戟」。
 * 具体判定与持久化见 {@link LoyaltyUnlockTracker}。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class LoyaltyUnlockEvents {

	private LoyaltyUnlockEvents() {
	}

	@SubscribeEvent
	public static void onServerTick(ServerTickEvent.Post event) {
		net.minecraft.server.MinecraftServer server = event.getServer();
		if (server.getTickCount() % 20 != 0) {
			return;
		}
		LoyaltyUnlockTracker.scanPlayers(server.overworld());
	}
}
