package full_funny.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.environment.BlindnessFogEnvironment;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * <b>幽闭雾的唯一生效点已移到 {@link SodiumIrisFogBridgeMixin}。</b>
 *
 * <p>原版 {@link BlindnessFogEnvironment} 仍负责产生「球形可见区」的雾距
 * （environmentalStart = 0.25·f、End = f，f 最大 5），这是机制载体，不加改动；
 * 把雾距压到 2.5 格、雾色压黑、以及淡出插值，统一在 {@code FogRenderer#setupFog}
 * 的 RETURN 做一次，避免在环境循环里和 RETURN 两处重复插值。
 *
 * <p>本 mixin 保留空注入只为维持结构稳定；普通失明药水完全不受影响。
 */
@Mixin(BlindnessFogEnvironment.class)
public abstract class BlindnessFogEnvironmentMixin {

	@Inject(method = "setupFog", at = @At("RETURN"), require = 0)
	private void fullfunny$sculkBlindFog(FogData data, Camera camera, ClientLevel level,
			float partialTick, DeltaTracker deltaTracker, CallbackInfo ci) {
	}
}
