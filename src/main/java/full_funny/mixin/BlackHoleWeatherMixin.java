package full_funny.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import full_funny.client.BlackHoleCache;
import full_funny.entity.BlackHoleEntity;

/**
 * 黑洞内部不出现闪电的天空闪光。
 *
 * <p>闪电实体本身在黑洞内部会被服务端卸载，但雷暴那一下"天空闪白"是客户端全局效果
 * （{@code ClientLevel.getSkyFlashTime}），跟实体无关，所以要在客户端把它压掉：
 * 只要玩家位于某个黑洞的黑球内部，就返回 0（不闪）。
 *
 * <p>{@code require = 0}：万一原版方法名有出入，这个 mixin 会静默失效，不会崩游戏。
 *
 * <h2>26.1.2 目标核实</h2>
 * {@code net.minecraft.client.multiplayer.ClientLevel}
 * （{@code build2612/src2612/net/minecraft/client/multiplayer/ClientLevel.java}）：
 * <ul>
 *   <li>{@code private int skyFlashTime} 第 147 行；</li>
 *   <li>{@code private int getSkyFlashTime()} 第 817 行 → 描述符 {@code getSkyFlashTime()I}；</li>
 *   <li>使用点：第 260 行（{@code EnvironmentAttributes.SKY_COLOR} 混入闪光色）、
 *       第 263 行（{@code SKY_LIGHT_FACTOR}）、第 297 行（每 tick 递减）。</li>
 * </ul>
 * 26.1.2 把 1.21.1 的"天空颜色里混闪光"改成了 {@code EnvironmentAttributeSystem} 的
 * time-based layer（第 256-266 行），但<b>两处闪光仍然都经过 {@code getSkyFlashTime()}</b>，
 * 所以在这个方法 HEAD 取消、返回 0 依旧等价于 1.21.1 的"黑洞里不闪"。
 * 注意 26.1.2 里该方法是 {@code private}（没有 {@code @Override}），Mixin 注入私有无参方法没问题；
 * 唯一改动是 method 补上描述符 {@code "getSkyFlashTime" → "getSkyFlashTime()I"}。
 */
@Mixin(ClientLevel.class)
public abstract class BlackHoleWeatherMixin {

    @Inject(method = "getSkyFlashTime()I", at = @At("HEAD"), cancellable = true, require = 0)
    private void fullfunny$noFlashInsideHole(CallbackInfoReturnable<Integer> cir) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        for (BlackHoleEntity hole : BlackHoleCache.holes()) {
            double radius = hole.getRenderRadius();
            if (radius <= 0.0D) continue;
            if (player.distanceToSqr(hole) <= radius * radius) {
                cir.setReturnValue(0);   // 黑洞内部：不闪
                return;
            }
        }
    }
}
