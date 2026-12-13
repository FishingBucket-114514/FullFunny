package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.world.level.MoonPhase;

import full_funny.client.SculkBlindnessClient;

/**
 * 幽闭期间隐藏太阳 / 月亮 / 星星。
 *
 * <p>天空和天体是在雾之前渲染的，而且 {@code SkyRenderer} 的天体绘制不受雾距影响 ——
 * 所以即使把雾压到 2 格，太阳月亮仍会亮在天上（玩家截图实测）。
 * 这里在 {@code renderSunMoonAndStars} 入口直接取消绘制，天空渐变本身保留。
 */
@Mixin(SkyRenderer.class)
public abstract class EnclosureSkyMixin {

	@Inject(method = "renderSunMoonAndStars", at = @At("HEAD"),
			cancellable = true, require = 1)
	private void fullfunny$hideCelestials(PoseStack poseStack, float partialTick,
			float rainLevel, float darkness, MoonPhase moonPhase,
			float skyBrightness, float tickDelta, CallbackInfo ci) {
		// ★ 只在「雾还在」时隐藏天体：雾散完之后天空应随之回来（此时画面可能仍是黑白，
		//   由后处理负责恢复饱和度），否则会出现「天空全黑 + 地形清楚」的割裂感。
		if (SculkBlindnessClient.fadeFogStrength() > 0.0F) {
			ci.cancel();
		}
	}
}
