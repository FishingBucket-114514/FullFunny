package full_funny.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;

import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import full_funny.client.DiscTargetClient;

/**
 * <b>准星变色</b>：在「我右键」索敌方式下点了目标之后，把准星染成轮廓色 {@code D97AFE}
 * （玩家要求「此时准星变色，和外轮廓颜色一致」）。
 *
 * <p>为什么改这一处而不是整个图层重画：{@code Gui#extractCrosshair} 里除了准星本身，
 * 还会顺手画「攻击指示器」的三个 sprite。用 {@code RenderGuiLayerEvent} 取消整层再自己画，
 * 等于要把攻击指示器那一整套（攻击冷却、{@code AttackRange}、满格判断）复制一遍，
 * 以后原版一改就不同步。这里只把<b>那一次</b> {@code blitSprite} 换成带 tint 的重载：
 * 攻击指示器因为 sprite 不是 {@code hud/crosshair}，会原样走白色分支。
 *
 * <p>只染准星本体、不染指示器的判断在 {@link DiscTargetClient#crosshairTint(Identifier)} 里。
 */
@OnlyIn(Dist.CLIENT)
@Mixin(Gui.class)
public class GuiCrosshairColorMixin {

	/**
	 * 把准星那一次 {@code blitSprite(pipeline, sprite, x, y, w, h)} 改成可带颜色的版本。
	 *
	 * <p>目标描述符是 6 参数那个重载（{@code (RenderPipeline, Identifier, int, int, int, int)}）——
	 * 同一方法里攻击指示器的「满格 / 底条」也用它，所以必须靠 sprite 再筛一次。
	 */
	@Redirect(method = "extractCrosshair", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V"))
	private void fullFunny$tintedCrosshair(GuiGraphicsExtractor graphics, RenderPipeline pipeline,
			Identifier sprite, int x, int y, int width, int height) {
		int tint = DiscTargetClient.crosshairTint(sprite);
		if (tint == 0) {
			graphics.blitSprite(pipeline, sprite, x, y, width, height);
		} else {
			graphics.blitSprite(pipeline, sprite, x, y, width, height, tint);
		}
	}
}
