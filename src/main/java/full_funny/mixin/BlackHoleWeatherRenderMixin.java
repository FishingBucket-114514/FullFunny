package full_funny.mixin;

import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.client.BlackHoleCache;
import full_funny.entity.BlackHoleEntity;

/**
 * 黑洞内部不渲染雨/雪。
 *
 * <h2>26.1.2 的注入点变化</h2>
 * 1.21.1 的 {@code LevelRenderer#renderRainSnow}（旧名 {@code renderSnowAndRain}）已经不存在。
 * 26.1.2 的雨雪被抽成了独立类 {@link WeatherEffectRenderer}：
 * <ul>
 *   <li>{@code LevelRenderer#addWeatherPass} 只负责往 frame graph 里挂一个 pass，</li>
 *   <li>真正画雨雪的是 {@code WeatherEffectRenderer#render(Vec3 cameraPos, WeatherRenderState,
 *       @Nullable LevelRenderState)}（{@code build2612/src2612/net/minecraft/client/renderer/
 *       WeatherEffectRenderer.java:128}，被 LevelRenderer.java:824 调用）。</li>
 * </ul>
 * 所以在新的「真正画雨雪」那一层 HEAD 取消即可，效果与 1.21.1 完全相同（整帧不画天气）。
 * 注意 26.1.2 还有一个 {@code @Deprecated} 的 2 参数 {@code render(Vec3, WeatherRenderState)}
 * （:124），它的方法体就是转调这里的 3 参数版本，所以<b>只注入 3 参数版本就覆盖两条路径</b>。
 *
 * <p>相机位置<b>不用再去取</b>：{@code cameraPos} 就是本方法的第一个参数
 * （LevelRenderer 传的 {@code levelRenderState.cameraRenderState.pos}），
 * 也就是 1.21.1 版里 {@code mc.gameRenderer.getMainCamera().getPosition()} 的同一个值。
 * （顺便：{@code Camera#getPosition()} 在 26.1.2 已改名 {@code Camera#position()}。）
 *
 * <p>{@code require = 0}：万一方法签名有出入，静默失效，不会崩游戏。
 */
@Mixin(WeatherEffectRenderer.class)
public abstract class BlackHoleWeatherRenderMixin {

    // 26.1.2 的 render 有两个重载（2 参数 @Deprecated / 3 参数正式版），
    // 这里写全描述符，避免 Mixin 在重载之间猜。
    @Inject(
        method = "render(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
        at = @At("HEAD"), cancellable = true, require = 0)
    private void fullfunny$noWeatherInsideHole(Vec3 cameraPos, WeatherRenderState renderState,
                                               LevelRenderState levelRenderState, CallbackInfo ci) {
        for (BlackHoleEntity hole : BlackHoleCache.holes()) {
            double radius = hole.getRenderRadius();
            if (radius <= 0.0D) continue;
            double dx = cameraPos.x - hole.getX();
            double dy = cameraPos.y - (hole.getY() + hole.getBbHeight() * 0.5D);
            double dz = cameraPos.z - hole.getZ();
            if (dx * dx + dy * dy + dz * dz <= radius * radius) {
                ci.cancel();   // 黑洞内部：不画雨水/雪
                return;
            }
        }
    }
}
