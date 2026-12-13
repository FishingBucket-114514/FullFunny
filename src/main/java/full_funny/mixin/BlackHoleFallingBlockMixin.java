package full_funny.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.entity.BlackHoleEntity;

/**
 * 让"被黑洞吸走的掉落方块"在客户端也真的往黑洞飞。
 *
 * <p>为什么必须客户端也做一遍：原版 {@code FallingBlockEntity.tick()} 是
 * <b>完全覆盖</b>的（内部只做 applyGravity + move，不调用 {@code super.tick()}/{@code baseTick()}），
 * 所以服务端发来的"移动包"在客户端<b>不会被应用到位置</b> ——
 * 结果就是服务端明明把这些方块挪向黑洞了，客户端却一直画在出生点，
 * 看起来就是"一大堆方块悬在空中不动"。
 *
 * <p>这里在 {@code FallingBlockEntity.tick()} 的 TAIL 补上客户端位移：
 * 范围内的掉落方块每 tick 朝黑洞中心挪一步（和服务端同一个速度函数形状），
 * 并且清掉它自己的速度/重力，纯由我们驱动。服务端仍然负责权威判定与最终卸载。
 *
 * <h2>26.1.2 目标核实</h2>
 * {@code net.minecraft.world.entity.item.FallingBlockEntity}（包名与 1.21.1 相同，
 * 见 {@code build2612/src2612/net/minecraft/world/entity/item/FallingBlockEntity.java:56}）：
 * <ul>
 *   <li>{@code public class FallingBlockEntity extends Entity} 第 56 行；</li>
 *   <li>{@code @Override public void tick()} 第 147 行 → 描述符 {@code tick()V}。</li>
 * </ul>
 * 用到的 {@code setNoGravity / setDeltaMovement / setPos(double,double,double) /
 * distanceToSqr(Entity) / level() / getX/getY/getZ / getBbHeight} 在
 * {@code Entity.java} 第 1419 / 3660 / 471 / 1765 / 3992 / 3680+ / 3614 行均存在且未改签名。
 * 因此本文件只把两处 {@code method = "tick"} 改成带描述符的 {@code "tick()V"}，
 * HEAD/TAIL、{@code require = 0} 与全部数学公式、常量保持原样。
 */
@Mixin(FallingBlockEntity.class)
public abstract class BlackHoleFallingBlockMixin {

    /** 与 IceHitProcedure 保持一致：R=1.5 时吸引半径为 16 格。 */
    private static final double FULL_FUNNY_RANGE_AT_BASE = 16.0D;
    private static final double FULL_FUNNY_BASE_RADIUS = 1.5D;
    private static final double FULL_FUNNY_MAX_SPEED = (21.78D / 20.0D) * 1.35D;

    @Inject(method = "tick()V", at = @At("HEAD"), require = 0)
    private void fullfunny$stopOwnGravity(CallbackInfo ci) {
        FallingBlockEntity self = (FallingBlockEntity) (Object) this;
        // noGravity 不是同步数据：服务端设了，客户端这份仍是 false，
        // 于是原版 tick 会先 applyGravity 把它往下拽，再被下面的 TAIL 拉向黑洞 = 抽搐。
        // 这里在它自己的 tick 之前把重力关掉（客户端本地生效），抽搐就没了。
        if (fullfunny$insideAnyHole(self)) {
            self.setNoGravity(true);
            self.setDeltaMovement(Vec3.ZERO);
        }
    }

    /** 该方块是否在某个黑洞的吸引范围内。 */
    private static boolean fullfunny$insideAnyHole(FallingBlockEntity self) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return false;
        for (BlackHoleEntity hole : full_funny.client.BlackHoleCache.holes()) {
            float radius = hole.getRenderRadius();
            if (radius <= 0.0F || !hole.isAlive()) continue;
            double range = full_funny.client.BlackHoleCache.rangeOf(hole);
            if (self.distanceToSqr(hole) <= range * range) return true;
        }
        return false;
    }

    @Inject(method = "tick()V", at = @At("TAIL"), require = 0)
    private void fullfunny$flyIntoBlackHole(CallbackInfo ci) {
        FallingBlockEntity self = (FallingBlockEntity) (Object) this;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || self.level() != level) return;

        for (BlackHoleEntity hole : full_funny.client.BlackHoleCache.holes()) {
            float radius = hole.getRenderRadius();
            if (radius <= 0.0F || !hole.isAlive()) continue;

            double range = full_funny.client.BlackHoleCache.rangeOf(hole);
            double dx = hole.getX() - self.getX();
            double dy = hole.getY() - self.getY();
            double dz = hole.getZ() - self.getZ();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > range || dist < 1.0E-4D) continue;

            // 边界 0.35 → 中心 1.47，和服务端同一个曲线形状
            double speed = Math.min(FULL_FUNNY_MAX_SPEED,
                0.35D + (FULL_FUNNY_MAX_SPEED - 0.35D) * (1.0D - dist / range));
            double step = Math.min(speed, dist);
            self.setDeltaMovement(Vec3.ZERO);   // 不让它自己的重力/移动插一脚
            self.setPos(self.getX() + dx / dist * step,
                        self.getY() + dy / dist * step,
                        self.getZ() + dz / dist * step);
            return;
        }
    }
}
