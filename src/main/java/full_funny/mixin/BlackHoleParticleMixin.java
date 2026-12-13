package full_funny.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.entity.BlackHoleEntity;

/**
 * 让黑洞把范围内的粒子吸进去。
 *
 * <p>粒子是纯客户端对象（服务端没有粒子实体），而原版 {@code ParticleEngine} 的粒子列表是私有字段，
 * 从外部拿不到，所以这里用 Mixin 挂到 {@code Particle.tick()} 的开头：
 * 每个粒子在自己 tick 前先看一眼"在不在某个黑洞的范围内"，在就把它往黑洞中心拉，
 * 拉到中心附近就直接让它过期（被吞掉）。
 *
 * <p>用的都是 {@code @Shadow} 到的保护字段（{@code x/y/z} 与 {@code xo/yo/zo}），
 * 位置和上一帧位置一起改，粒子才会平滑地飞过去而不是拖影。
 *
 * <p>注意：这个 mixin 只注册在 {@code full_funny.mixins.json} 的 "client" 数组里 ——
 * {@code Particle} 是客户端类，放进通用 "mixins" 会让专用服务器加载失败。
 *
 * <h2>26.1.2 目标核实</h2>
 * {@code net.minecraft.client.particle.Particle}（{@code build2612/src2612/net/minecraft/
 * client/particle/Particle.java}）：
 * <ul>
 *   <li>{@code public void tick()} → 描述符 {@code tick()V}，第 93 行；</li>
 *   <li>{@code protected double xo/yo/zo} 第 22-24 行、{@code protected double x/y/z} 第 25-27 行；</li>
 *   <li>{@code protected int age} 第 39 行、{@code protected int lifetime} 第 40 行。</li>
 * </ul>
 * 字段可见性与 1.21.1 完全一致，所以 8 个 {@code @Shadow} 一行都不用改，
 * 唯一改动是注入方法名补上描述符 {@code "tick" → "tick()V"}（抗重载歧义）。
 */
@Mixin(Particle.class)
public abstract class BlackHoleParticleMixin {

    @Shadow protected double x;
    @Shadow protected double y;
    @Shadow protected double z;
    @Shadow protected double xo;
    @Shadow protected double yo;
    @Shadow protected double zo;
    @Shadow protected int age;
    @Shadow protected int lifetime;

    /** 与 IceHitProcedure 里的吸引半径基准保持一致：R=1.5 时 10.25 格。 */
    private static final double FULL_FUNNY_RANGE_AT_BASE = 10.25D;
    /** 与 IceHitProcedure.BASE_RADIUS 一致。 */
    private static final double FULL_FUNNY_BASE_RADIUS = 1.5D;

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void fullfunny$suckIntoBlackHole(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;

        for (BlackHoleEntity hole : full_funny.client.BlackHoleCache.holes()) {
            float radius = hole.getRenderRadius();
            if (radius <= 0.0F || !hole.isAlive()) continue;

            // 范围随半径增长，和方块/生物的吸引范围同一个公式
            double range = full_funny.client.BlackHoleCache.rangeOf(hole);
            double dx = hole.getX() - this.x;
            double dy = (hole.getY() + hole.getBbHeight() * 0.5D) - this.y;
            double dz = hole.getZ() - this.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            // ★ 已经进入黑球内部（黑洞内）的粒子直接销毁：
            //   雨、雪、任何粒子在黑洞里都不应该被渲染（里面只有纯黑）。
            if (dist <= radius) {
                this.age = this.lifetime;
                return;
            }
            if (dist > range || dist < 1.0E-4D) continue;

            // ★ 已经进入黑球内部（黑洞内）的粒子直接销毁：
            //   雨、雪、任何粒子在黑洞里都不应该被渲染（只有纯黑的内部）。
            if (dist <= radius) {
                this.age = this.lifetime;
                return;
            }

            // 越靠近吸得越快（0.05 ~ 0.45 格/tick），到了中心附近直接过期 = 被吞掉
            double speed = 0.05D + 0.40D * (1.0D - dist / range);
            double step = Math.min(speed, dist);
            this.x += dx / dist * step;
            this.y += dy / dist * step;
            this.z += dz / dist * step;
            // 上一帧位置一起挪，避免拖影
            this.xo += dx / dist * step;
            this.yo += dy / dist * step;
            this.zo += dz / dist * step;

            if (dist <= Math.max(radius * 0.5D, 0.35D)) {
                this.age = this.lifetime;   // 让它下一 tick 自然消失（等价于被吞）
            }
            return;   // 一个粒子只受最近的那个黑洞影响
        }
    }
}
