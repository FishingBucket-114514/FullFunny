package full_funny.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import full_funny.FullFunnyMod;
import full_funny.entity.DiscDispenseBehavior;
import full_funny.item.ThrowingDiscItem;
import full_funny.util.HeavyDiscReference;

/**
 * <b>让普通发射器直接用飞盘自己的发射行为</b>（玩家要求：
 * 「目前普通发射器还是不能像旋风发射器一样发射飞盘」）。
 *
 * <h3>为什么不能只靠 {@code DispenserBlock.registerBehavior}</h3>
 * <p>原版发射器取行为走
 * {@code DispenserBlock#getDispenseMethod(Level, ItemStack)}：
 * <pre>
 *   DispenseItemBehavior behavior = DISPENSER_REGISTRY.get(itemStack.getItem());
 *   return behavior != null ? behavior : getDefaultDispenseMethod(itemStack);
 * </pre>
 * 而 {@code DISPENSER_REGISTRY} 是一个 <b>{@link java.util.IdentityHashMap}</b>
 * —— 键按<b>引用</b>比较，不是按注册表 ID。本模组已经把 8 种飞盘注册进去了
 * （日志里的「已为 8 种飞盘注册发射器行为」），但查表依然取不到，
 * 于是落到 {@code getDefaultDispenseMethod} → {@code DefaultDispenseItemBehavior}
 * → 盘被当成普通物品「啪」地弹出来，完全不发射。
 *
 * <p>NeoForge 侧也没有另一条注册通道（扫过 {@code neoforge-26.1.2.71-universal.jar}，
 * 没有任何类引用 {@code DISPENSER_REGISTRY}，也没有发射器相关的注册事件），
 * 所以只能在这里拦。
 *
 * <h3>做法</h3>
 * <p>直接在 {@code getDispenseMethod} 的入口判断：<b>槽里是飞盘就返回飞盘自己的行为</b>，
 * 完全绕开那张注册表。这样发射器与旋风发射器走的是同一套
 * {@link DiscDispenseBehavior}（射程 0.25 倍 + 飞回发射器），行为完全一致。
 *
 * <p>只拦 {@code DispenserBlock} 本身，{@code DropperBlock} 覆盖了
 * {@code getDispenseMethod}，不受影响（投掷器仍按原版吐物品）。
 */
@Mixin(DispenserBlock.class)
public class DispenserDiscBehaviorMixin {

	@Inject(method = "getDispenseMethod", at = @At("HEAD"), cancellable = true)
	private void full_funny$useDiscBehavior(Level level, ItemStack stack,
			CallbackInfoReturnable<DispenseItemBehavior> cir) {
		if (!isDisc(stack)) {
			return;
		}
		// ★ 这一行<b>每次</b>红石激活都会打。玩家反馈「发射器被红石激活时不发射飞盘」，
		//   而旧日志里连一个字符都没有 —— 说明这条注入根本没被走到（要么发射器压根没触发，
		//   要么取行为的不是这个方法）。留着这行，下次再出问题能立刻分辨是哪一边。
		FullFunnyMod.LOGGER.info("[disc-dispenser] 发射器命中飞盘物品：{}", stack.getItem());
		cir.setReturnValue(DiscDispenseBehavior.INSTANCE);
	}

	/**
	 * <b>另一面也能再触发一次</b>（玩家反馈：「触发后在另一面触发失效，必须把触发用的红石块挖掉才能继续」）。
	 *
	 * <p>原版 {@code neighborChanged} 只在 {@code shouldTrigger && !isTriggered}（上升沿）才排 tick；
	 * 第一面红石块一直供电时 {@code TRIGGERED} 恒为 true，在另一面再加信号不会排 tick。
	 * 这里在尾部补判：只要仍有信号、槽里还有飞盘，就补排<b>一次</b> 4 刻后的 tick —— 不必再挖红石块复位。
	 *
	 * <p>★ <b>刻意不做「持续供电连发」</b>：玩家明确撤销过连发——按钮脉冲会被续排成多次发射，
	 * 断电瞬间还会因排队 tick 再打一发。这里只跟随每一次红石邻块变化补一次，按钮按下仍然一发型一次，
	 * 红石断开（{@code hasNeighborSignal} 为 false）时一律不补。
	 */
	@Inject(method = "neighborChanged", at = @At("TAIL"))
	private void full_funny$retriggerFromAnySide(BlockState state, Level level, BlockPos pos,
			net.minecraft.world.level.block.Block block,
			net.minecraft.world.level.redstone.Orientation orientation,
			boolean movedByPiston, CallbackInfo ci) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return;
		}
		if (!state.getValue(DispenserBlock.TRIGGERED)) {
			return;
		}
		if (!level.hasNeighborSignal(pos) && !level.hasNeighborSignal(pos.above())) {
			return;
		}
		if (!hasDiscInside(serverLevel, pos)) {
			return;
		}
		level.scheduleTick(pos, state.getBlock(), 4);
	}

	/** 发射器里是否还留有至少一枚飞盘（空了就不再补触发，避免空转咔咔响）。 */
	private static boolean hasDiscInside(ServerLevel level, BlockPos pos) {
		DispenserBlockEntity blockEntity = level.getBlockEntity(pos, BlockEntityType.DISPENSER).orElse(null);
		if (blockEntity == null) {
			return false;
		}
		for (int slot = 0; slot < blockEntity.getContainerSize(); slot++) {
			if (isDisc(blockEntity.getItem(slot))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 是不是飞盘：本模组的飞盘类，或者带 {@code full_funny:throwing_discs} 标签的物品。
	 *
	 * <p>★ 必须保持 {@code private static}：Mixin 里除注入方法外的成员会被<b>合并进目标类</b>
	 * {@link DispenserBlock}，而 Mixin 规定合并进来的 static 方法只能是 private，
	 * 否则 APPLY 阶段抛 {@code InvalidMixinException: contains non-private static method}
	 * 直接崩在启动（{@code Blocks} 的静态初始化）。这行不要改成 public / 包私有。
	 */
	private static boolean isDisc(ItemStack stack) {
		if (stack == null || stack.isEmpty()) {
			return false;
		}
		return stack.getItem() instanceof ThrowingDiscItem
				|| HeavyDiscReference.isThrowingDisc(stack);
	}
}
