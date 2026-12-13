package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;

import org.jspecify.annotations.Nullable;

import java.util.Comparator;

@EventBusSubscriber
public class MathNBTIceTick1Procedure {
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Pre event) {
		execute(event, event.getEntity().level(), event.getEntity().getX(), event.getEntity().getY(), event.getEntity().getZ(), event.getEntity());
	}

	public static void execute(LevelAccessor world, double x, double y, double z, Entity entity) {
		execute(null, world, x, y, z, entity);
	}

	private static void execute(@Nullable Event event, LevelAccessor world, double x, double y, double z, Entity entity) {
		if (entity == null)
			return;
		if (entity.getPercentFrozen() * 100 >= 1) {
			{
				final Vec3 _center = new Vec3(x, (y + entity.getBbHeight() / 2d), z);
				for (Entity entityiterator : world.getEntitiesOfClass(Entity.class, new AABB(_center, _center).inflate(4 / 2d), e -> true).stream().sorted(Comparator.comparingDouble(_entcnd -> _entcnd.distanceToSqr(_center))).toList()) {
					entityiterator.clearFire();
					if (!(entityiterator == entity)) {
						if (entityiterator instanceof LivingEntity) {
							if (entity.getTicksFrozen() > entityiterator.getTicksFrozen()) {
								entityiterator.setTicksFrozen(entityiterator.getTicksFrozen() + 3);
								entity.setTicksFrozen(entity.getTicksFrozen() - 3);
							}
						}
					}
				}
			}
		}
	}
}