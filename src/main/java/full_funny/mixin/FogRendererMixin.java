package full_funny.mixin;

import java.lang.reflect.Field;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;

import full_funny.FullFunnyMod;
import full_funny.client.SculkBlindnessClient;

/**
 * <b>幽闭雾的诊断点</b>。
 *
 * <p>雾距 / 雾色统一由 {@link SodiumIrisFogBridgeMixin} 在 {@code setupFog} 的 RETURN
 * 写入（一次性插值，避免二次 lerp 把淡出强度平方）。
 *
 * <p>这里只做一件事：把<b>真正上传进 UBO</b> 的雾参数按秒打一条日志，用于确认
 * 「雾是否真的被写进去了」。如果日志里 {@code envEnd/renderEnd} 已经是 2.5 而画面
 * 仍能看远，问题就在渲染器（例如雾被全局关闭 / 光影包自绘雾），不在我们写入的值上。
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {

	private static int logCounter;

	private static Boolean fogEnabledCache;

	@Inject(method = "updateBuffer", at = @At("HEAD"), require = 1)
	private void fullfunny$enclosureFogUbo(FogData data, CallbackInfo ci) {
		float strength = SculkBlindnessClient.fadeFogStrength();
		if (strength <= 0.0F) {
			return;
		}
		// 60fps 下约每 1 秒一条，避免刷屏。
		if ((logCounter++ & 63) != 0) {
			return;
		}
		FullFunnyMod.LOGGER.info(
				"[enclosure-fog2] uploaded envEnd={} renderEnd={} skyEnd={} color=({},{},{}) a={} strength={} fogEnabled={}",
				data.environmentalEnd, data.renderDistanceEnd, data.skyEnd,
				data.color.x, data.color.y, data.color.z, data.color.w,
				strength, fogEnabled());
	}

	private static boolean fogEnabled() {
		if (fogEnabledCache == null) {
			try {
				Field field = FogRenderer.class.getDeclaredField("fogEnabled");
				field.setAccessible(true);
				fogEnabledCache = field.getBoolean(null);
			} catch (Throwable ignored) {
				fogEnabledCache = Boolean.TRUE;
			}
		}
		return fogEnabledCache;
	}
}
