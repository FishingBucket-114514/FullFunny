package full_funny.procedures;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;

import full_funny.init.FullFunnyModMobEffects;

public class ArrowThroughShootingTickProcedure {

    public static void execute(Entity projectileEntity) {

        if (!(projectileEntity instanceof Projectile projectile)) return;
        if (!(projectile.getOwner() instanceof LivingEntity owner)) return;
        if (!owner.hasEffect(FullFunnyModMobEffects.THROUGH_SHOOTING)) return;

        // ★ 本模组发射器射出去的弹药<b>不吃</b>「穿透射击」的破坏力。
        //
        //   原因：发射器的整套弹道规则是「遇到方块就停」（见
        //   WhirlwindLauncherFiring#risePhase / descendPhase 的注释 —— 破坏力设计已整体取消），
        //   而这里会沿运动方向把「硬度 ≥ 0 且 < 50」的方块一路刨掉、掉落物还塞进玩家背包。
        //   玩家身上挂着穿透射击时用发射器打一发，看到的就是「弹药把沿途方块全砸掉、
        //   还说它自己落地不变方块」—— 两条规则互相打架。
        //   标记由 WhirlwindLauncherFiring#endBoost 摘掉，所以只覆盖「还在被发射器推进」的那段。
        if (projectile.entityTags().contains(full_funny.entity.WhirlwindLauncherFiring.LAUNCHED_TAG)) return;

        Level level = projectile.level();
        if (level.isClientSide()) return;

        // ========== 1. 无视重力 ==========
        projectile.setNoGravity(true);

        // ========== 2. 沿运动方向连续破坏方块 + 生成粒子 ==========
        if (level instanceof ServerLevel serverLevel) {
            Vec3 motion = projectile.getDeltaMovement();
            if (motion.lengthSqr() > 0.0001) {
                Vec3 dir = motion.normalize();
                double speed = motion.length();
                double step = 0.25;

                double ox = projectile.getX();
                double oy = projectile.getY();
                double oz = projectile.getZ();

                // 采样点常常落在同一个方块里，重复处理同一个 BlockPos 是纯浪费
                BlockPos last = null;
                boolean brokeAny = false;
                for (double d = 0; d <= speed; d += step) {
                    BlockPos pos = BlockPos.containing(ox + dir.x * d, oy + dir.y * d, oz + dir.z * d);
                    if (pos.equals(last)) continue;
                    last = pos;
                    if (destroyBlockAt(serverLevel, pos, owner)) {
                        brokeAny = true;
                    }
                }
                // 破坏方块时的第一人称挥手。每 tick 最多一次，避免刷屏
                if (brokeAny && owner instanceof ServerPlayer serverPlayer) {
                    serverPlayer.swing(InteractionHand.MAIN_HAND, true);
                }
            }
        }

        // ========== 3. 节流：每 3 tick 执行一次追踪 ==========
        if (projectile.tickCount % 3 != 0) {
            return;
        }

        // ========== 4. 追踪附近生物 ==========
        LivingEntity target = findTarget(projectile, owner);
        if (target != null) {
            Vec3 targetPos = target.position().add(0, target.getBbHeight() * 0.5, 0);
            Vec3 currentPos = projectile.position();
            Vec3 dir = targetPos.subtract(currentPos).normalize();
            double speed = Math.max(projectile.getDeltaMovement().length(), 0.75);
            projectile.setDeltaMovement(dir.scale(speed));
            projectile.needsSync = true;
        }
    }

    /**
     * 破坏指定位置的方块，掉落物进 owner 背包，并生成方块破坏粒子。
     * 限制：硬度必须 ≥ 0 且 < 50（排除基岩、黑曜石等）。
     *
     * @return 是否真的破坏了方块（调用方据此决定要不要让玩家挥手）
     */
    private static boolean destroyBlockAt(ServerLevel serverLevel, BlockPos pos, LivingEntity owner) {

        BlockState state = serverLevel.getBlockState(pos);
        if (state.isAir()) return false;

        float hardness = state.getDestroySpeed(serverLevel, pos);
        if (hardness < 0 || hardness >= 50) return false;

        Block block = state.getBlock();

        // 掉落物进玩家背包
        if (owner instanceof Player player) {
            ItemStack drop = new ItemStack(block.asItem());
            if (!drop.isEmpty()) {
                if (!player.getInventory().add(drop)) {
                    player.drop(drop, false);
                }
            }
        }

        // 破坏方块（不产生自然掉落）
        serverLevel.destroyBlock(pos, false, owner);

        // 生成方块破坏粒子
        serverLevel.sendParticles(
            new BlockParticleOption(ParticleTypes.BLOCK, state),
            pos.getX() + 0.5,
            pos.getY() + 0.5,
            pos.getZ() + 0.5,
            15,
            0.3, 0.3, 0.3,
            0.05
        );

        return true;
    }

    /**
     * 追踪附近生物。
     *
     * 优先级梯度：
     *   1. 非驯服生物（优先）
     *   2. 同级别中，离弹射物越近越优先
     *   3. 已驯服生物（永远最低）
     *
     * 排除：发射者本人、同队伍生物、已死亡生物。
     */
    private static LivingEntity findTarget(Projectile projectile, LivingEntity owner) {

        Level level = projectile.level();
        double range = 32.0;

        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;

        for (LivingEntity candidate : level.getEntitiesOfClass(
                LivingEntity.class,
                projectile.getBoundingBox().inflate(range))) {

            if (candidate == owner) continue;
            if (!candidate.isAlive()) continue;
            if (candidate.isAlliedTo(owner)) continue;

            // 判断是否已驯服
            boolean isTamed = candidate instanceof TamableAnimal tamable && tamable.isTame();

            // 优先级：非驯服 = 0，已驯服 = 1
            int tier = isTamed ? 1 : 0;

            double distToProjectile = candidate.distanceTo(projectile);

            // 评分：先按 tier，再按距离
            double score = tier * 100000.0 + distToProjectile;

            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }
}