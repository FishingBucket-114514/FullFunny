package full_funny.procedures;

import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.ARGB;

import full_funny.init.FullFunnyModBlocks;

@EventBusSubscriber
public class GalacticAnvilEventHandlerProcedure {

    /** 击退免疫期是 5 tick，所以没必要每一 tick 都扫描一次范围内的实体。 */
    private static final int TICK_INTERVAL = 2;

    private static final DustParticleOptions IMPACT_DUST =
            new DustParticleOptions(ARGB.colorFromFloat(1.0F, 0.5F, 0.0F, 0.5F), 1.0F);

    @SubscribeEvent
    public static void onEntityTick(EntityTickEvent.Post event) {
        Entity entity = event.getEntity();

        // 1. 仅在服务端执行
        if (!(entity.level() instanceof ServerLevel serverLevel)) return;

        // 2. 必须是掉落的方块实体
        if (!(entity instanceof FallingBlockEntity fallingBlock)) return;

        // 3. 必须是银河铁砧才能执行
        if (!fallingBlock.getBlockState().is(FullFunnyModBlocks.GALACTIC_ANVIL.get())) return;

        // 4. 【性能】节流：击退本身有 5 tick 免疫期，扫描间隔可以放宽
        if (entity.tickCount % TICK_INTERVAL != 0) return;

        // 获取实体当前坐标和下落高度
        double x = entity.getX();
        double y = entity.getY();
        double z = entity.getZ();
        float fallDist = (float) fallingBlock.fallDistance;

        // 5. 以实体为中心，半径4格的完美正方体
        AABB aabb = new AABB(x - 4, y - 4, z - 4, x + 4, y + 4, z + 4);

        for (Entity target : serverLevel.getEntities(fallingBlock, aabb)) {
            // 只要是活体实体且不是铁砧自己
            if (target instanceof LivingEntity living && !(target instanceof FallingBlockEntity)) {

                CompoundTag targetData = target.getPersistentData();
                long currentTime = serverLevel.getGameTime();
                long lastKnockbackTime = targetData.getLongOr("LastKnockbackTime", 0L);

                // 6. 检查是否处于 5 Tick 的免疫期内
                if (currentTime - lastKnockbackTime < 5) {
                    continue; // 还在免疫期，跳过本次击退
                }

                // 7. 更新击退时间标记
                targetData.putLong("LastKnockbackTime", currentTime);

                // 8. 造成伤害（伤害值 = 下落高度）
                if (fallDist > 0) {
                    living.hurt(serverLevel.damageSources().fallingBlock(fallingBlock), fallDist);
                }

                // 9. 在目标位置生成少许紫色 Dust 粒子
                serverLevel.sendParticles(
                    IMPACT_DUST,
                    target.getX(), target.getY() + 1.0, target.getZ(),
                    5, 0.2, 0.2, 0.2, 0.01
                );

                // 10. 施加向外的推力
                double dx = target.getX() - x;
                double dz = target.getZ() - z;
                double distSq = dx * dx + dz * dz;

                if (distSq > 0.01) {
                    double dist = Math.sqrt(distSq);
                    double knockbackStrength = 0.4 + (1.0 / dist);

                    double pushX = (dx / dist) * knockbackStrength;
                    double pushZ = (dz / dist) * knockbackStrength;

                    target.push(pushX, 0.1, pushZ);
                }
            }
        }
    }
}