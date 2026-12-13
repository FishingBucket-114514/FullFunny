package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import full_funny.client.SculkBlindnessClient;

/**
 * 光影兼容（<b>仅 Iris 生效</b>）：让幽闭的黑雾范围与不开光影时一致。
 *
 * <p>反编译 + BSL_v10.1.8 静态核实：
 * <ul>
 *   <li>Iris 的 {@code blindFactor = clamp(0,1,clamp(0,1,失明剩余/20)*2-1)²}，
 *       客户端每刻补的 30 刻隐藏失明 ⇒ 正好 1.0；</li>
 *   <li>BSL 的黑雾只走 {@code BlindFog()}：
 *       {@code fog = (1-exp(-6*(d*blindFactor*0.2)³))*blindFactor}。
 *       {@code blindFactor=1} 时在 2.5 格只黑掉 <b>52.8%</b>，到约 5 格才全黑 ——
 *       这就是「开光影能看见远处蜘蛛脸、可见范围更大」的直接原因。
 *       （蜘蛛眼 shader 的亮度还被 {@code pow(...,2.2)*4.0} 与 deferred 的平方再放大，
 *       所以最先漏出来的总是那双眼睛。）</li>
 * </ul>
 *
 * <p>修法：幽闭期间把 Iris 交给 shaderpack 的 {@code blindFactor} 放大到 <b>1.28</b>，
 * 于是 BSL 在 <b>2.47 格</b>就全黑，和不光影的 {@code SCULK_FOG_END=2.5} 一致。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>目标类只在 Iris 里存在，用<b>字符串类名</b>，并放在单独的
 *       {@code full_funny_iris.mixins.json}（required=false）—— 没装 Iris 时静默跳过，
 *       不开光影的路径一行都不改；</li>
 *   <li>只有 {@code SculkBlindnessClient.fadeFogStrength() > 0}（幽闭中 / 淡出中）才放大，
 *       普通失明药水、普通场景原样返回；</li>
 *   <li>天空 / 日月 / 星星由 {@link EnclosureSkyMixin} 独立处理，这里只会让它们更黑，不会漏。</li>
 * </ol>
 */
@Mixin(targets = "net.irisshaders.iris.uniforms.HardcodedCustomUniforms", remap = false)
public abstract class IrisBlindFactorBridgeMixin {

	/** 1.0 → 1.28：BSL 的 BlindFog 在 2.5 格刚好饱和。 */
	private static final float ENCLOSURE_GAIN = 0.28F;

	@Inject(method = "getBlindFactor", at = @At("RETURN"),
			cancellable = true, remap = false, require = 1)
	private static void fullfunny$enclosureBlindFactor(CallbackInfoReturnable<Float> cir) {
		float strength = SculkBlindnessClient.fadeFogStrength();
		if (strength <= 0.0F) {
			return;
		}
		float value = cir.getReturnValue();
		if (value > 0.0F) {
			cir.setReturnValue(value * (1.0F + ENCLOSURE_GAIN * strength));
		}
	}
}
