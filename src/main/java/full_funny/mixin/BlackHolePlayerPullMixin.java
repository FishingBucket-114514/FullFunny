package full_funny.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.entity.BlackHoleEntity;

/**
 * 玩家被黑洞吸引（客户端本地位移）。
 *
 * <p>为什么必须在客户端：玩家位置与物理是客户端权威的 —— 服务端给玩家的速度会被客户端
 * 自己的移动/飞行逻辑每 tick 覆盖，所以"吸玩家"只能在客户端做。
 *
 * <p><b>不更改玩家重力</b>：这里不做任何 setNoGravity / 坠落距离处理，只按曲线推位置。
 * 玩家是否受重力完全保持原样（跳、落、飞行都不受影响）。
 *
 * <h2>26.1.2 目标核实</h2>
 * {@code net.minecraft.client.player.LocalPlayer}
 * （{@code build2612/src2612/net/minecraft/client/player/LocalPlayer.java}）：
 * {@code @Override public void tick()} 第 230 行 → 描述符 {@code tick()V}。
 * 用到的 {@code isSpectator()}（{@code Entity.java:340}）、{@code setPos(double,double,double)}
 * （{@code Entity.java:471}）、{@code setDeltaMovement(Vec3)}（{@code Entity.java:3660}）、
 * {@code getBbHeight()}（{@code Entity.java:3614}）签名均未变；
 * {@code Minecraft.player} 仍是 public 字段（{@code Minecraft.java:353}）。
 * 因此只把 {@code method = "tick"} 改成带描述符的 {@code "tick()V"}，
 * TAIL、{@code require = 0}、速度曲线常量（1.5 / 2.5 / 4.0 / 5.0）全部保持原样。
 */
@Mixin(LocalPlayer.class)
public abstract class BlackHolePlayerPullMixin {

    private static final double SPEED_MIN = 1.5D;
    private static final double SPEED_MAX = 2.5D;
    private static final double SPEED_CORE = 4.0D;
    private static final double FULL_DISTANCE = 5.0D;

    @Inject(method = "tick()V", at = @At("TAIL"), require = 0)
    private void fullfunny$pullPlayerIntoHole(CallbackInfo ci) {
        LocalPlayer self = (LocalPlayer) (Object) this;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != self || mc.level == null) return;
        if (self.isSpectator()) return;

        for (BlackHoleEntity hole : full_funny.client.BlackHoleCache.holes()) {
            float radius = hole.getRenderRadius();
            double reach = hole.getRenderReach();
            if (radius <= 0.0F || reach <= 0.0D) continue;   // reach=0 表示规则关闭 / 未同步

            double dx = hole.getX() - self.getX();
            double dy = (hole.getY() + hole.getBbHeight() * 0.5D) - (self.getY() + self.getBbHeight() * 0.5D);
            double dz = hole.getZ() - self.getZ();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > reach || dist < 1.0E-3D) continue;

            double u = dist / reach;
            double speed = SPEED_MIN + (SPEED_MAX - SPEED_MIN) * (1.0D - u * u);
            if (dist < FULL_DISTANCE) {
                speed = SPEED_MAX + (SPEED_CORE - SPEED_MAX) * (1.0D - dist / FULL_DISTANCE);
            }
            double step = Math.min(speed, dist);
            self.setPos(self.getX() + dx / dist * step,
                        self.getY() + dy / dist * step,
                        self.getZ() + dz / dist * step);
            self.setDeltaMovement(Vec3.ZERO);
            return;
        }
    }
}
