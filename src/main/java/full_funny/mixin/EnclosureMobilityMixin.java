package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.entity.player.Player;

import full_funny.init.FullFunnyModMobEffects;

/**
 * <b>幽闭带来的失明不许限制移动（玩家要求：仍然能奔跑）。</b>
 *
 * <p>原版 {@code Player#isMobilityRestricted()} 的实现就一句
 * {@code return this.hasEffect(MobEffects.BLINDNESS)}，它被两处用到
 * （26.1.2 实测只有这两处）：
 * <ul>
 *   <li>{@code LocalPlayer#isSprintingPossible(boolean)} —— 决定能不能起跑 / 要不要中止奔跑；
 *       幽闭会连带给一份原版失明（服务端为了原版黑雾，客户端还会补一份隐藏失明给光影包用），
 *       于是玩家被这条卡住，<b>完全跑不动</b>；</li>
 *   <li>{@code Player#canCriticalAttack(Entity)} —— 失明时不能暴击。</li>
 * </ul>
 *
 * <p>幽闭是我们自己造的「感官」减益：画面变灰、黑雾贴脸，但<b>没有理由禁止移动</b>。
 * 所以这里只在<b>身上确实有幽闭</b>时把这条限制整个摘掉 —— 普通失明（鱿鱼墨汁、
 * 其它模组、原版指令）不受影响，原版失明的黑雾 / 画面也一点不动（那些读的是
 * {@code hasEffect(BLINDNESS)} 本身，不是这个方法）。
 *
 * <p>为什么不去改 {@code LocalPlayer#isSprintingPossible}：那个方法是私有的，
 * 只能靠 {@code @Redirect} 精确命中里面那一次 {@code isMobilityRestricted()} 调用，
 * 目标描述符绑死在 {@code LocalPlayer} 上，版本一换就失效；
 * 而 {@code Player#isMobilityRestricted} 是公开的、语义就是「失明限制移动」，稳定得多。
 */
@Mixin(Player.class)
public abstract class EnclosureMobilityMixin {

	@Inject(method = "isMobilityRestricted", at = @At("HEAD"), cancellable = true)
	private void full_funny$enclosureKeepsMobility(CallbackInfoReturnable<Boolean> cir) {
		Player self = (Player) (Object) this;
		if (self.hasEffect(FullFunnyModMobEffects.ENCLOSURE)) {
			cir.setReturnValue(false);
		}
	}
}
