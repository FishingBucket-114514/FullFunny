package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import net.minecraft.client.Camera;

import full_funny.client.FullFunnyZoom;

/**
 * 放宽 {@code Camera#tickFov} 里 FOV 修饰符的<b>上限</b>，让「缩小」真的能缩到配置值。
 *
 * <p>26.1.2 的 {@code Camera.tickFov()} 末尾是
 * {@code this.fovModifier = Mth.clamp(this.fovModifier, 0.1F, 1.5F);}：
 * 配置允许缩小到 0.5 倍时，需要修饰符 ≈ 2，会被 1.5 截断 —— 画面滚一点就停住。
 * 所以这里只替换那个 {@code 1.5F} 常量，新上限由
 * {@link FullFunnyZoom#fovModifierUpperClamp(float)} 按当前倍率算：
 * 没在缩小时原样返回 1.5（与不装模组完全一致），缩小时才放宽到「刚好够用」。
 *
 * <p>为什么用 {@code @ModifyConstant} 而不是 {@code @Redirect}：
 * {@code tickFov} 里只有这一个 1.5F 常量，替换它不影响同方法里的 0.5F（平滑系数）和 0.1F（下限）。
 */
@Mixin(Camera.class)
public abstract class CameraZoomClampMixin {

	@ModifyConstant(method = "tickFov()V", constant = @Constant(floatValue = 1.5F))
	private float full_funny$widenUpperClampForZoomOut(float original) {
		return FullFunnyZoom.fovModifierUpperClamp(original);
	}
}
