package full_funny.mixin;

import net.minecraft.world.effect.MobEffectInstance;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 给「幽匿飞盘被回收时按经过时间扣减效果时长」提供精确写 {@code duration} 的入口。
 *
 * <p>{@link MobEffectInstance#withScaledDuration(float)} 是<b>按比例</b>复制、而且最小只到 1 刻，
 * 做不到「减去 N 刻」；新建实例再 {@code addEffect} 又会被原版的
 * {@code MobEffectInstance#update} 取较长值给抵消。所以直接用 {@code @Accessor} 改私有字段，
 * 然后 {@code LivingEntity#forceAddEffect} 触发差值同步。
 *
 * <p>★ 必须是 {@code interface}：{@code @Accessor} 只能声明在 interface 里，写进 class 会被 Mixin
 * 拒绝。但目标 {@link MobEffectInstance} 是普通 class —— 这是 Mixin 支持的「interface mixin」用法
 * （把访问器接口「贴」到目标类上，运行时由实现方强制转换成该接口调用），
 * 目标是 class 并不构成类型不匹配。静态校验工具按「interface mixin 必须贴 interface」报错属于
 * 误报，见 {@code tools/verify_mixins.py} 的豁免名单。
 */
@Mixin(MobEffectInstance.class)
public interface MobEffectInstanceDurationMixin {

	/** 精确设置剩余刻数（服务端回收结算专用）。 */
	@Accessor("duration")
	void fullfunny$setDuration(int duration);
}
