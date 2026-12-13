package full_funny.events;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import net.minecraft.world.entity.player.Player;

import full_funny.FullFunnyMod;
import full_funny.util.HeavyMaceReference;

/** 服务端兜底：创造模式主手拿超新星巨锤时取消左键挖方块。 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class SupernovaWarhammerCreativeGuard {

	private SupernovaWarhammerCreativeGuard() {
	}

	@SubscribeEvent
	public static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
		Player player = event.getEntity();
		if (player != null && player.getAbilities().instabuild
				&& HeavyMaceReference.isSupernova(player.getMainHandItem())) {
			event.setCanceled(true);
		}
	}
}
