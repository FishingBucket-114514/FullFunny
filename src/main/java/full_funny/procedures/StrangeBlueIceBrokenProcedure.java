package full_funny.procedures;

import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.core.particles.SimpleParticleType;

import java.util.Comparator;

import full_funny.init.FullFunnyModParticleTypes;

public class StrangeBlueIceBrokenProcedure {
	public static void execute(LevelAccessor world, double x, double y, double z) {
		{
			final Vec3 _center = new Vec3(x, y, z);
			for (Entity entityiterator : world.getEntitiesOfClass(Entity.class, new AABB(_center, _center).inflate(16 / 2d), e -> true).stream().sorted(Comparator.comparingDouble(_entcnd -> _entcnd.distanceToSqr(_center))).toList()) {
				entityiterator.clearFire();
				if (entityiterator instanceof LivingEntity) {
					if (world instanceof ServerLevel _level)
						_level.sendParticles((SimpleParticleType) (FullFunnyModParticleTypes.FREEZING.get()), (entityiterator.getX()), (entityiterator.getY() + entityiterator.getBbHeight() / 2d), (entityiterator.getZ()), 25, 0.25, (-0.25), 0.25,
								0.05);
					entityiterator.setTicksFrozen(entityiterator.getTicksFrozen() + 540);
					if (entityiterator instanceof Player _player && !_player.level().isClientSide())
						_player.sendSystemMessage(Component.translatable("message.full_funny.strange_blue_ice_dug"));
					entityiterator.getPersistentData().putDouble("IceTick", (entityiterator.getTicksFrozen()));
					entityiterator.getPersistentData().putDouble("StrongIceTick", (entityiterator.getTicksFrozen()));
				}
			}
		}
	}
}
