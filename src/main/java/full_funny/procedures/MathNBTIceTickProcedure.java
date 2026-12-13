package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.Event;

import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.particles.SimpleParticleType;

import org.jspecify.annotations.Nullable;

import full_funny.init.FullFunnyModParticleTypes;

@EventBusSubscriber
public class MathNBTIceTickProcedure {
	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Pre event) {
		execute(event, event.getEntity().level(), event.getEntity());
	}

	public static void execute(LevelAccessor world, Entity entity) {
		execute(null, world, entity);
	}

	private static void execute(@Nullable Event event, LevelAccessor world, Entity entity) {
		if (entity == null)
			return;
		if (entity.getPersistentData().getDoubleOr("IceTick", 0) > 0) {
			entity.getPersistentData().putDouble("IceTick", (entity.getTicksFrozen()));
			if (entity.getPersistentData().getDoubleOr("StrongIceTick", 0) > 0) {
				entity.getPersistentData().putDouble("StrongIceTick", (entity.getPersistentData().getDoubleOr("StrongIceTick", 0) - 1));
				if (entity.getPercentFrozen() * 100 >= 1) {
					if (world instanceof ServerLevel _level)
						_level.sendParticles((SimpleParticleType) (FullFunnyModParticleTypes.FREEZING.get()), (entity.getX()), (entity.getY() + entity.getBbHeight() / 2d), (entity.getZ()), Mth.nextInt(RandomSource.create(), 3, 7), 0.25, (-0.25),
								0.25, 0.05);
					if (entity instanceof LivingEntity _entity && !_entity.level().isClientSide()) {
						_entity.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 2, 4, false, false));
						_entity.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 2, 255, false, false));

						// ★ 取消使用物品：小白无法拉弓、掠夺者无法用工具
						if (_entity.isUsingItem()) {
							_entity.stopUsingItem();
						}
					}
				}
			}
		}
	}
}