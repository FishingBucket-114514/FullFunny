package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.entity.Entity;

import full_funny.client.SupernovaWarhammerClientGlow;

/**
 * 把「本地玩家标组生物」的发光轮廓染成所属分组的颜色。
 *
 * <p>原版 {@code LevelRenderer} 只在实体要被画轮廓时调用 {@code entity.getTeamColor()}
 * （见 1.21.1 {@code LevelRenderer.java:1020-1025}），然后拿返回值设置 outline 的颜色。
 * 所以这里返回分组色不会影响名牌 / 普通渲染，只影响轮廓。
 *
 * <p>旧实现靠一个全局计分板队伍上色，副作用是名牌也变色、所有玩家共享。
 * 改成逐客户端 + 分组颜色后：只有「我标过组的生物」按我的分组颜色发光，
 * 别的玩家完全看不到。
 *
 * <h2>26.1.2 迁移说明</h2>
 * <ul>
 *   <li>目标方法<b>原样还在</b>：{@code Entity.java:335} {@code public int getTeamColor()}，
 *       描述符 {@code getTeamColor()I} 与 1.21.1 完全一致 → 注入点无需改动。</li>
 *   <li>调用点从 {@code LevelRenderer} 挪到了实体渲染的 render-state 提取阶段：
 *       {@code EntityRenderer.java:283}
 *       {@code state.outlineColor = appearsGlowing ? ARGB.opaque(entity.getTeamColor()) : 0;}。
 *       「只在发光轮廓时取色」的语义没变，所以本 mixin 的效果（只染轮廓、不动名牌）也不变。</li>
 *   <li>本文件唯一改动：{@code method} 由裸方法名改成带描述符的 {@code "getTeamColor()I"}，
 *       让注入目标在构建期就被钉死。判断条件、{@code cancellable}、返回值处理、
 *       {@code HEAD} 注入点全部与 1.21.1 版逐行一致。</li>
 * </ul>
 */
@Mixin(Entity.class)
public abstract class EntityTeamColorMixin {

	@Inject(method = "getTeamColor()I", at = @At("HEAD"), cancellable = true)
	private void full_funny$goldenOutlineForMyMarks(CallbackInfoReturnable<Integer> cir) {
		Entity self = (Entity) (Object) this;
		if (SupernovaWarhammerClientGlow.isMyMark(self)) {
			cir.setReturnValue(SupernovaWarhammerClientGlow.markColor(self));
		}
	}
}
