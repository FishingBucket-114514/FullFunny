package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.MouseHandler;

import full_funny.client.FullFunnyZoom;

/**
 * 放大时把鼠标灵敏度按倍率一起缩小（和自由视角里「转视角速度 ÷ 倍率」一致）。
 *
 * <p>只收窄 FOV 不降灵敏度的话，4 倍镜下鼠标动同样的像素、准星在屏幕上会扫过 4 倍的距离，
 * 远处目标根本对不准 —— 这也是原版望远镜 / 常见变焦模组都会做的一步。
 *
 * <p>缩放的是 {@link MouseHandler} 这一帧累计的鼠标位移（{@code turnPlayer} 一进来就用它算转身，
 * 用完立刻清零），所以只影响「转身」这一件事：界面里的鼠标、攻击 / 使用物品都不受影响。
 * 没在放大（{@link FullFunnyZoom#zoom()} 返回 1）时这段代码什么都不做。
 *
 * <h2>26.1.2 迁移说明</h2>
 * <ul>
 *   <li><b>{@code turnPlayer} 的签名变了</b>：{@code MouseHandler.java:382} 现在是
 *       {@code private void turnPlayer(double mousea)}（描述符 {@code turnPlayer(D)V}），
 *       参数是两次鼠标回调之间的时长，供原版「平滑镜头 / 电影镜头」按时间插值用；
 *       1.21.1 那个布尔参数的同名方法已经不存在。所以注入注解写成
 *       {@code @Inject(method = "turnPlayer(D)V", at = @At("HEAD"))}，
 *       回调签名相应改成 {@code (double mousea, CallbackInfo ci)}。</li>
 *   <li>两个 {@code @Shadow} 字段<b>都还在、名字与类型没变</b>：
 *       {@code MouseHandler.java:54} {@code private double accumulatedDX;}、
 *       {@code MouseHandler.java:55} {@code private double accumulatedDY;}。</li>
 *   <li>注入时机仍然等价：{@code turnPlayer} 内部正是用 {@code accumulatedDX/accumulatedDY}
 *       算转身量（{@code MouseHandler.java:390-403}），所以在 HEAD 处把它们除以倍率，
 *       最终 {@code player.turn(...)} 的增量就同比缩小 —— 「缩放期间屏蔽 / 减速转向」的原意不变。
 *       本帧位移的清零从 {@code turnPlayer} 内部挪到了调用方
 *       {@code handleAccumulatedMovement}（{@code MouseHandler.java:362-363}），
 *       但仍在转身之后立即清零，因此只在 {@code turnPlayer} 入口缩放一次不会重复生效；
 *       界面拖动 / 点按读的是同两个字段，且读取发生在 {@code turnPlayer} 之前
 *       （{@code :335-336}、{@code :341}），所以不会被本 mixin 改到。</li>
 * </ul>
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerZoomMixin {

	@Shadow
	private double accumulatedDX;

	@Shadow
	private double accumulatedDY;

	@Inject(method = "turnPlayer(D)V", at = @At("HEAD"))
	private void full_funny$scaleSensitivityWhileZoomed(double mousea, CallbackInfo ci) {
		double zoom = FullFunnyZoom.zoom();
		if (zoom > 1.001D) {
			this.accumulatedDX /= zoom;
			this.accumulatedDY /= zoom;
		}
	}
}
