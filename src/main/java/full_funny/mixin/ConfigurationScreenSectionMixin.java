package full_funny.mixin;

import net.neoforged.neoforge.client.gui.ConfigurationScreen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * <b>配置页重建钩子：震屏开关切换后立即刷新两个阈值的可编辑状态。</b>
 *
 * <p>NeoForge 的 {@code ConfigurationSectionScreen} 在某个值变化时只调用
 * {@code onChanged(key)} 记录“已修改 / 需要重启”，<b>不会重建控件列表</b>。
 * 而“震屏关闭时阈值变灰 / 不可编辑”是在过滤阶段应用的，如果不在开关变化后
 * 重建一次，玩家必须关闭再打开配置页才能看到效果。
 *
 * <p>这里只在 key 是 {@code screen_shake_enabled} 时调用一次原版的
 * {@code rebuild()}：重建过程会重新走一遍我们注册的
 * {@code FullFunnyConfigScreen} 过滤器，于是两个阈值立即变灰 / 恢复。
 * 其它配置项变化不触发重建，行为与原版一致。
 *
 * <h2>26.1.2 迁移说明</h2>
 * <ul>
 *   <li>目标内部类<b>原样还在</b>：{@code ConfigurationScreen.java:590}
 *       {@code public static class ConfigurationSectionScreen extends OptionsSubScreen}
 *       → mixin 的 {@code targets} 字符串不用改。</li>
 *   <li>{@code onChanged} 还在：{@code ConfigurationScreen.java:679}
 *       {@code protected void onChanged(String key)}（描述符
 *       {@code onChanged(Ljava/lang/String;)V}），所以注入注解改成带描述符的写法。
 *       它仍被各控件的变更回调调用（{@code :863/866}、{@code :903/906}、
 *       {@code :931/934}、{@code :968/971}、{@code :1008/1011}、{@code :1179/1182}），
 *       TAIL 注入点照样在“记录已修改”之后执行。</li>
 *   <li>{@code @Shadow} 的 {@code rebuild()} 也还在：{@code ConfigurationScreen.java:691}
 *       {@code protected ConfigurationScreen.ConfigurationSectionScreen rebuild()}
 *       —— 可见性（{@code protected}）、非抽象、返回类型都与 1.21.1 一致，
 *       所以影子声明不用改。（同名方法在子类 {@code ConfigurationListScreen} 里有覆写：
 *       {@code :455} 的 {@code onChanged}、{@code :308} 的 {@code rebuild}，
 *       与 1.21.1 的结构相同；本 mixin 只作用于基类那一份，语义不变。）</li>
 *   <li>判断条件（{@code key != null && key.endsWith("screen_shake_enabled")}）与
 *       重建调用逐行保持原样。</li>
 * </ul>
 */
@Mixin(targets = "net.neoforged.neoforge.client.gui.ConfigurationScreen$ConfigurationSectionScreen")
public abstract class ConfigurationScreenSectionMixin {

	/** 原版受保护方法：重建当前配置页的控件列表。 */
	@Shadow
	protected abstract ConfigurationScreen.ConfigurationSectionScreen rebuild();

	@Inject(method = "onChanged(Ljava/lang/String;)V", at = @At("TAIL"))
	private void fullFunny$rebuildAfterScreenShakeToggle(String key, CallbackInfo ci) {
		if (key != null && key.endsWith("screen_shake_enabled")) {
			this.rebuild();
		}
	}
}
