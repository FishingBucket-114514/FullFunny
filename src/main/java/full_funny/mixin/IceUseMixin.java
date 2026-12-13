package full_funny.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import full_funny.FullFunnyConfig;
import full_funny.procedures.IceUseMixinProcedureProcedure;

/**
 * 冰块「按住右键蓄力、松开发射」的三处原版钩子。
 *
 * <h2>26.1.2 的三处签名变化（逐条在 {@code build2612/src2612/net/minecraft/world/item/Item.java} 核实）</h2>
 * <ol>
 *   <li><b>{@code use} 不再返回 {@code InteractionResultHolder<ItemStack>}，而是 {@link InteractionResult}。</b>
 *       1.21.1 的 {@code InteractionResultHolder.consume(stack)} 在 26.1.2 对应
 *       {@link InteractionResult#CONSUME}（{@code new Success(SwingSource.NONE, ItemContext.DEFAULT)}，
 *       Result 枚举里 {@code CONSUME} 就是「已消耗、不改手持物」那一档；原版
 *       {@code Item#use} 自己进入使用状态的 {@code BLOCKS_ATTACKS} 分支返回的也是它，见 Item.java:218）。
 *       所以这里返回 {@code InteractionResult.CONSUME} 与 1.21.1 的语义逐字等价。</li>
 *   <li><b>{@code getUseDuration} 一字未变</b>：仍是 {@code (ItemStack, LivingEntity) -> int}（Item.java:328）。</li>
 *   <li><b>{@code releaseUsing} 由 {@code void} 变成 {@code boolean}</b>（Item.java:337）。
 *       这个 boolean 的含义是「松手后要不要应用 after-use 组件副作用」——
 *       {@code ItemStack#releaseUsing} 只在返回 true 时才调 {@code applyAfterUseComponentSideEffects}（ItemStack.java:798-806）。
 *       1.21.1 的 void 版本<b>从来不做</b>这件事，所以这里注入 {@code CallbackInfoReturnable<Boolean>}
 *       但<b>不改返回值</b>，让原版 {@code return false} 照旧生效 = 与 1.21.1 完全一致。</li>
 * </ol>
 *
 * <p>注入点本身（HEAD / 方法名 / remap 标记）与 1.21.1 版本逐字相同，只换了参数与返回类型。
 */
@Mixin(Item.class)
public abstract class IceUseMixin {

    /**
     * 右键空气 / 实体 / 方块时触发。
     * 返回 CONSUME，让玩家进入"使用中"状态。
     */
    @Inject(method = "use", at = @At("HEAD"), cancellable = true, remap = false)
    private void onUse(Level level, Player player, InteractionHand hand,
                       CallbackInfoReturnable<InteractionResult> cir) {

        ItemStack stack = player.getItemInHand(hand);

        // 26.1.2：ItemStack#is(Item) 由 net.minecraft.core.TypedInstance#is(T) 默认方法提供，调用写法不变。
        // ★ 首页「冰块投掷玩法」关掉时，原版冰块就该只是可放置的方块：这里不拦截、不进入使用状态。
        if (stack.is(net.minecraft.world.item.Items.ICE) && FullFunnyConfig.iceThrowingEnabled()) {
            player.startUsingItem(hand);
            cir.setReturnValue(InteractionResult.CONSUME);
        }
    }

    /**
     * 返回使用总时长 128000 tick。
     * ⚠️ 1.21.1 / 26.1.2 中此方法都带 LivingEntity 参数（签名未变）
     */
    @Inject(method = "getUseDuration", at = @At("HEAD"), cancellable = true, remap = false)
    private void onGetUseDuration(ItemStack stack, LivingEntity entity,
                                  CallbackInfoReturnable<Integer> cir) {
        if (stack.is(net.minecraft.world.item.Items.ICE) && FullFunnyConfig.iceThrowingEnabled()) {
            // 与 IceUseMixinProcedureProcedure 里的 usedTicks 计算共用同一个常量
            cir.setReturnValue(IceUseMixinProcedureProcedure.USE_DURATION_TICKS);
        }
    }

    /**
     * 玩家松开右键时触发，在这里发射冰弹。
     *
     * <p>26.1.2 里 {@code releaseUsing} 返回 boolean（是否应用 after-use 组件副作用），
     * 1.21.1 是 void。这里<b>不设返回值</b>：原版方法体照常跑完并 {@code return false}，
     * 行为与 1.21.1 的 void 版本一致（不触发任何组件副作用）。
     */
    @Inject(method = "releaseUsing", at = @At("HEAD"), remap = false)
    private void onReleaseUsing(ItemStack stack, Level level, LivingEntity entity,
                                int remainingUseTicks, CallbackInfoReturnable<Boolean> cir) {

        if (!stack.is(net.minecraft.world.item.Items.ICE)) return;
        // 玩法关掉时不发射；正常也不会走到这里（onUse 没让进入使用状态），这里防的是
        // 玩家蓄力途中把开关关掉 / 老存档残留的 using 状态。
        if (!FullFunnyConfig.iceThrowingEnabled()) return;

        IceUseMixinProcedureProcedure.execute(entity, level, stack, remainingUseTicks);
    }
}
