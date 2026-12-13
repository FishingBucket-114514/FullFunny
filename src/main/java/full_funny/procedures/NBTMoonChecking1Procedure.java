package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.particles.ParticleTypes;

import org.jspecify.annotations.Nullable;

@EventBusSubscriber
public class NBTMoonChecking1Procedure {
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Pre event) {
		execute(event, event.getEntity().level(), event.getEntity().getX(), event.getEntity().getZ(), event.getEntity());
	}

	public static void execute(LevelAccessor world, double x, double z, Entity entity) {
		execute(null, world, x, z, entity);
	}

	private static void execute(@Nullable Event event, LevelAccessor world, double x, double z, Entity entity) {
		if (entity == null)
			return;
		if (entity.getPersistentData().getDoubleOr("LifeDamage", 0) >= 1) {
			if (world instanceof ServerLevel _level)
				_level.sendParticles(ParticleTypes.PORTAL, ((entity.getEyePosition()).x()), ((entity.getEyePosition()).y() - 0.3), ((entity.getEyePosition()).z()), 1, 0, 0, 0, 1);
		}
		if (entity.getPersistentData().getDoubleOr("LifeDamage", 0) >= 2) {
			NBTMoonChecking2Procedure.execute(world, x, z, entity);
		}
	}
}