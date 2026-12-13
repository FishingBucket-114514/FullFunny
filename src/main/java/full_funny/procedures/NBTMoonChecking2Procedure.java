package full_funny.procedures;

import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Mth;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.component.DataComponents;

public class NBTMoonChecking2Procedure {
	public static void execute(LevelAccessor world, double x, double z, Entity entity) {
		if (entity == null)
			return;
		double Angle = 0;
		double ParticleRadius = 0;
		double px = 0;
		double py = 0;
		double AngleStep = 0;
		double pz = 0;
		entity.getPersistentData().putDouble("LifeDamage", 0);
		if (entity instanceof LivingEntity _entity3)
			_entity3.hurt(localizedDamageSource(new DamageSource(world.holderOrThrow(DamageTypes.GENERIC), entity, entity), "\u7070\u98DE\u70DF\u706D"), (float) ((entity instanceof LivingEntity _livEnt ? _livEnt.getMaxHealth() : -1) * 0.15));
		ParticleRadius = 1;
		Angle = 0;
		AngleStep = 0.08;
		while (Angle < 2 * Math.PI) {
			px = x + ParticleRadius * Math.cos(Angle);
			pz = z + ParticleRadius * Math.sin(Angle);
			py = entity.getY() + 0.6;
			world.addParticle(ParticleTypes.END_ROD, px, py, pz, ((-1.2) * ParticleRadius * Math.cos(Angle) * 0.075), (Mth.nextDouble(RandomSource.create(), -0.01, 0.01)), ((-1.2) * ParticleRadius * Math.sin(Angle) * 0.075));
			Angle = AngleStep + Angle;
		}
		if (world instanceof ServerLevel _level)
			_level.sendParticles(ParticleTypes.END_ROD, x, (entity.getY()), z, 20, 0, 2.5, 0, 0.05);
		if (!entity.isAlive()) {
			if (!entity.level().isClientSide())
				entity.discard();
		}
	}

	private static DamageSource localizedDamageSource(DamageSource source, String trans) {
		return new DamageSource(source.typeHolder(), source.getEntity(), source.getDirectEntity()) {
			@Override
			public Component getLocalizedDeathMessage(LivingEntity msgEntity) {
				Component msgEntityName = msgEntity.getDisplayName();
				if (this.getEntity() == null && this.getDirectEntity() == null) {
					return msgEntity.getKillCredit() != null ? Component.translatable(trans + ".player", msgEntityName, msgEntity.getKillCredit().getDisplayName()) : Component.translatable(trans, msgEntityName);
				} else {
					Component component = this.getEntity() == null ? this.getDirectEntity().getDisplayName() : this.getEntity().getDisplayName();
					ItemStack heldItem = this.getEntity() instanceof LivingEntity _livingentity ? _livingentity.getMainHandItem() : ItemStack.EMPTY;
					return !heldItem.isEmpty() && heldItem.has(DataComponents.CUSTOM_NAME) ? Component.translatable(trans + ".item", msgEntityName, component, heldItem.getDisplayName()) : Component.translatable(trans, msgEntityName, component);
				}
			}
		};
	}
}