package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.item.MaceItem;

import full_funny.util.HeavyMaceReference;

/**
 * 创造模式主手拿超新星巨锤时<b>服务端</b>真正的破坏方块入口也拦住。
 *
 * <p>旧实现只在客户端 {@code MultiPlayerGameMode#startDestroyBlock/continueDestroyBlock}
 * 和一个 {@code PlayerInteractEvent.LeftClickBlock} 守卫上拦截。创造模式的 instabuild
 * 在服务端最终走的是 {@link ServerPlayerGameMode#destroyBlock(BlockPos)}，上面两处都拦不住
 * （事件可能在别的监听阶段被恢复、客户端预测与实际服务端状态不同步），所以这里补最后一道。
 *
 * <p>★ 超新星巨锤的物品类是 {@link MaceItem}（{@code SupernovaWarhammerItem extends MaceItem}），
 * 判断时既核对本体注册项、也核对它是 Mace 类，避免误伤别的物品。
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class CreativeHammerBlockBreakServerMixin {

	// ★ 不能写 `= null`：@Shadow 字段带初始化器时，编译器会把它塞进构造器，
	//   把原版 ServerPlayerGameMode.player 覆盖成 null ⇒ 进存档直接
	//   "无效的玩家数据"（getAbilities() NPE）。交给 Mixin 映射原字段即可。
	@Shadow
	protected ServerPlayer player;

	@Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true, require = 1)
	private void fullfunny$noCreativeHammerMining(BlockPos pos,
			CallbackInfoReturnable<Boolean> cir) {
		if (player == null || !player.getAbilities().instabuild) {
			return;
		}
		var held = player.getMainHandItem();
		if (held.getItem() instanceof MaceItem && HeavyMaceReference.isSupernova(held)) {
			cir.setReturnValue(false);
		}
	}
}
