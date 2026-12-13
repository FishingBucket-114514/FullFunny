package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;

import full_funny.util.HeavyMaceReference;

/**
 * 创造模式主手拿超新星巨锤时不再瞬间破坏方块。
 *
 * <p>创造模式的挖掘走 {@code MultiPlayerGameMode#startDestroyBlock/continueDestroyBlock}
 * 的 instabuild 分支，完全不看 {@code getDestroySpeed}，所以只在物品侧调 0 是没用的。
 * 这里在客户端预测阶段就拦下来；服务端另有 {@code SupernovaWarhammerCreativeGuard}
 * 取消同一个 LeftClickBlock 事件，两边一起堵住。
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class CreativeHammerBlockBreakMixin {

	@Inject(method = { "startDestroyBlock", "continueDestroyBlock" }, at = @At("HEAD"),
			cancellable = true, require = 0)
	private void fullfunny$noCreativeHammerMining(BlockPos pos, Direction direction,
			CallbackInfoReturnable<Boolean> cir) {
		Player player = Minecraft.getInstance().player;
		if (player != null && player.getAbilities().instabuild
				&& HeavyMaceReference.isSupernova(player.getMainHandItem())) {
			cir.setReturnValue(false);
		}
	}
}
