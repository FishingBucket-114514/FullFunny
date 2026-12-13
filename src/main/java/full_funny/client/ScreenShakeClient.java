package full_funny.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import full_funny.FullFunnyMod;

/** 超新星巨锤重击的客户端屏幕震动。 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class ScreenShakeClient {

	/**
	 * 客户端安全上限（tick）。必须与 {@code full_funny-common.toml} 里
	 * {@code screen_shake_min_duration} / {@code screen_shake_max_duration}
	 * 允许的最大值（10 秒）保持一致。
	 *
	 * <p>这里曾经写死成 {@code 1.33 秒 * 20 = 26.6 tick}，而 1.33 又恰好是当时的默认值，
	 * 于是 {@link #trigger} 会把服务端按配置算好的时长又削回 1.33 秒 ——
	 * 表现就是「配置里怎么改震动时间都是 1.33 秒」。时长只应由服务端的配置决定。
	 */
	private static final float MAX_DURATION_TICKS = (float) (10.0D * 20.0D);

	private static float ticks;
	private static float duration;
	private static float strength;
	private static float elapsed;

	private ScreenShakeClient() {
	}

	public static void trigger(float newStrength, float newDuration) {
		// 用 !(x > 0) 的写法同时挡掉 0 / NaN。
		if (!(newDuration > 0.0F) || !(newStrength > 0.0F)) {
			return;
		}
		newDuration = Math.min(newDuration, MAX_DURATION_TICKS);
		FullFunnyMod.LOGGER.debug("[full_funny] screen shake: strength={} duration={} ticks ({} s)",
				newStrength, newDuration, newDuration / 20.0F);
		if (ticks <= 0.0F) {
			// 上一段震动已经结束：完全按这次的参数重新开始。
			// 不能走下面的「衰减后再取最大」分支，否则旧振幅会残留下来，
			// 配置里调小振幅看起来同样「不生效」。
			strength = newStrength;
			duration = newDuration;
			ticks = newDuration;
			elapsed = 0.0F;
			return;
		}
		strength = Math.max(strength * 0.5F, newStrength);
		duration = Math.max(duration - elapsed, newDuration);
		ticks = duration;
		elapsed = 0.0F;
	}

	@SubscribeEvent
	public static void onClientTick(ClientTickEvent.Post event) {
		if (ticks > 0.0F) {
			ticks -= 1.0F;
			elapsed += 1.0F;
		}
	}

	@SubscribeEvent
	public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
		if (ticks <= 0.0F || duration <= 0.0F) {
			return;
		}
		float progress = ticks / duration;
		float amp = strength * progress * progress;
		double t = elapsed + event.getPartialTick();
		event.setYaw(event.getYaw() + (float) Math.sin(t * 2.3D) * amp);
		event.setPitch(event.getPitch() + (float) Math.cos(t * 3.1D) * amp * 0.8F);
		event.setRoll(event.getRoll() + (float) Math.sin(t * 3.7D) * amp * 0.55F);
	}
}
