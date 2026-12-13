package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.Entity;
import net.minecraft.network.chat.Component;

import org.jspecify.annotations.Nullable;

@EventBusSubscriber
public class MathNBTIceTick2Procedure {
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Pre event) {
		execute(event, event.getEntity());
	}

	public static void execute(Entity entity) {
		execute(null, entity);
	}

	private static void execute(@Nullable Event event, Entity entity) {
		if (entity == null)
			return;
		if (entity.getPersistentData().getDoubleOr("IceTick", 0) > 0) {
			if (entity.getPersistentData().getDoubleOr("StrongIceTick", 0) > 0) {
				if (entity.getPercentFrozen() * 100 >= 1) {
					if (entity.getTicksFrozen() > 0) {
						entity.getPersistentData().putBoolean("IceTick0Title", true);
						if (entity instanceof Player _player && !_player.level().isClientSide())
							_player.sendOverlayMessage(Component.translatable("message.full_funny.frostbite_warning",
									String.format(java.util.Locale.ROOT, "%.1f", entity.getTicksFrozen() / 20d)));
					}
				}
			}
		}
	}
}