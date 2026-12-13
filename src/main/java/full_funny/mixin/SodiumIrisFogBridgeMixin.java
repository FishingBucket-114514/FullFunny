package full_funny.mixin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.world.level.material.FogType;

import full_funny.FullFunnyMod;
import full_funny.client.SculkBlindnessClient;

/**
 * <b>Sodium / Iris 兼容桥：让光影包真正拿到幽闭的黑雾。</b>
 *
 * <p>反编译结论（sodium 0.9.1 + iris 1.11.2），两者都在 {@code FogRenderer#setupFog}
 * 的 RETURN 读取雾：Sodium 把 FogData 复制成自己的 {@code FogParameters}，
 * Iris 把 FogData.color 存进 {@code CapturedRenderingState} 供 shader 读。
 * 单改 FogData 会因为注入先后顺序被它们覆盖，所以这里同时做三件事（顺序无关）：
 * <ol>
 *   <li>改 FogData（含地形用的 renderDistanceStart/End）—— 若 Sodium / Iris 在我们之后读，直接读到黑；</li>
 *   <li>反射覆盖 Sodium 缓存的 FogParameters —— 若它已先复制走，直接改它的缓存；</li>
 *   <li>反射覆盖 Iris CapturedRenderingState 的 fogColor / fogDensity —— 若它已先捕获，直接改捕获值。</li>
 * </ol>
 *
 * <p>★ 淡出分两阶段：用 {@link SculkBlindnessClient#fadeFogStrength()} 把雾距 / 雾色
 * 从原版值插值到幽闭值，前 0.5 秒先散雾；饱和度由后处理单独在后 0.5 秒恢复。
 * 流体场景跳过。
 */
@Mixin(value = FogRenderer.class, priority = 500)
public abstract class SodiumIrisFogBridgeMixin {

	private static boolean diagLogged;

	/** 幽闭可见半径（格）：脚下方块可见（眼睛高 1.62 格），远处被黑雾吞掉。 */
	private static final float SCULK_FOG_END = 2.5F;

	/** BSL 光影雾公式 fog = viewLength * fogDensity / 1024 ⇒ 约 2.5 格处饱和全雾。 */
	private static final float SCULK_FOG_DENSITY = 410.0F;

	@Inject(method = "setupFog", at = @At("RETURN"), require = 1)
	private void fullfunny$sodiumFogBridge(Camera camera, int renderDistanceChunks,
			net.minecraft.client.DeltaTracker deltaTracker, float partialTick,
			net.minecraft.client.multiplayer.ClientLevel level,
			CallbackInfoReturnable<FogData> cir) {
		float strength = SculkBlindnessClient.fadeFogStrength();
		if (strength <= 0.0F || camera.getFluidInCamera() != FogType.NONE) {
			return;
		}
		FogData fog = cir.getReturnValue();
		float r = fog.color.x;
		float g = fog.color.y;
		float b = fog.color.z;
		float es = fog.environmentalStart;
		float ee = fog.environmentalEnd;
		float rs = fog.renderDistanceStart;
		float re = fog.renderDistanceEnd;
		float se = fog.skyEnd;
		float ce = fog.cloudEnd;

		fog.color.set(lerp(r, 0.0F, strength), lerp(g, 0.0F, strength),
				lerp(b, 0.0F, strength), 1.0F);
		fog.environmentalStart = lerp(es, 0.0F, strength);
		fog.environmentalEnd = lerp(ee, SCULK_FOG_END, strength);
		// ★ 地形 shader 读 renderDistanceStart/End，不是 environmental。这个点在原版
		//   设完 renderDistance 之后，压在这里才会让地形真正进入球形黑雾。
		fog.renderDistanceStart = lerp(rs, 0.0F, strength);
		fog.renderDistanceEnd = lerp(re, SCULK_FOG_END, strength);
		fog.skyEnd = lerp(se, SCULK_FOG_END, strength);
		fog.cloudEnd = lerp(ce, SCULK_FOG_END, strength);

		boolean sodium = overwriteSodium(strength);
		boolean iris = overwriteIris(strength);
		if (!diagLogged) {
			diagLogged = true;
			FullFunnyMod.LOGGER.info("[enclosure-fog] setupFog override: sodium={} iris={}", sodium, iris);
		}
	}

	/** 覆盖 Sodium 存在 FogRenderer 实例上的 FogParameters（含雾色与雾距）。 */
	private boolean overwriteSodium(float strength) {
		try {
			Field field = this.getClass().getDeclaredField("parameters");
			field.setAccessible(true);
			Object params = field.get(this);
			if (params == null) {
				return false;
			}
			Class<?> pc = params.getClass();
			float a = num(pc.getMethod("alpha").invoke(params));
			float r = num(pc.getMethod("red").invoke(params));
			float g = num(pc.getMethod("green").invoke(params));
			float b = num(pc.getMethod("blue").invoke(params));
			float es = num(pc.getMethod("environmentalStart").invoke(params));
			float ee = num(pc.getMethod("environmentalEnd").invoke(params));
			float rs = num(pc.getMethod("renderStart").invoke(params));
			float re = num(pc.getMethod("renderEnd").invoke(params));
			Constructor<?> ctor = pc.getConstructor(float.class, float.class, float.class, float.class,
					float.class, float.class, float.class, float.class);
			Object black = ctor.newInstance(
					lerp(r, 0.0F, strength), lerp(g, 0.0F, strength),
					lerp(b, 0.0F, strength), a,
					lerp(es, 0.0F, strength), lerp(ee, SCULK_FOG_END, strength),
					lerp(rs, 0.0F, strength), lerp(re, SCULK_FOG_END, strength));
			field.set(this, black);
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/**
	 * 覆盖 Iris 捕获的 fogColor / fogDensity。
	 *
	 * <p>BSL 等光影包地形雾走 {@code fog = viewLength * fogDensity / 1024.0}，
	 * 不读 fogStart/fogEnd；所以必须把 fogDensity 拉高（410 ⇒ 约 2.5 格）并压黑 fogColor。
	 * 分阶段淡出时读回 Iris 自己捕获的原值再插值，不会二次叠加。
	 */
	private boolean overwriteIris(float strength) {
		try {
			Class<?> state = Class.forName("net.irisshaders.iris.uniforms.CapturedRenderingState");
			Object inst = state.getField("INSTANCE").get(null);
			Object fog = state.getMethod("getFogColor").invoke(inst);
			float r = vec(fog, "x");
			float g = vec(fog, "y");
			float b = vec(fog, "z");
			float density = num(state.getMethod("getFogDensity").invoke(inst));
			state.getMethod("setFogColor", float.class, float.class, float.class)
					.invoke(inst, lerp(r, 0.0F, strength), lerp(g, 0.0F, strength),
							lerp(b, 0.0F, strength));
			state.getMethod("setFogDensity", float.class)
					.invoke(inst, lerp(density, SCULK_FOG_DENSITY, strength));
			return true;
		} catch (Throwable ignored) {
			return false;
		}
	}

	/** 读 org.joml.Vector3d 的公开 x/y/z（double）。 */
	private static float vec(Object value, String fieldName) {
		try {
			return (float) value.getClass().getField(fieldName).getDouble(value);
		} catch (Throwable ignored) {
			return 0.0F;
		}
	}

	private static float num(Object value) {
		return value instanceof Number n ? n.floatValue() : 0.0F;
	}

	private static float lerp(float from, float to, float t) {
		return from + (to - from) * t;
	}
}
