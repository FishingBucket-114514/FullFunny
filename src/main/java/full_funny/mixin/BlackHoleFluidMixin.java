package full_funny.mixin;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.client.BlackHoleCache;
import full_funny.entity.BlackHoleEntity;

/**
 * 黑洞内部不渲染任何流体。
 *
 * <p>为什么必须在这一层做：流体是半透明的独立渲染层，会画在"相机与黑球内壁之间"，
 * 靠黑球本体挡不住；而服务端即使不断把水清掉，海里/湖里的水也会从外面持续回流。
 * 所以在<b>流体镶嵌（tesselate）</b>这一步直接跳过黑球内部的流体 —— 无论水怎么回流，
 * 黑球内部永远看不到流体。
 *
 * <h2>26.1.2 的类名 / 签名变化（逐条核实于
 * {@code build2612/src2612/net/minecraft/client/renderer/block/FluidRenderer.java:74}）</h2>
 * <ul>
 *   <li>{@code net.minecraft.client.renderer.block.LiquidBlockRenderer} → {@link FluidRenderer}；</li>
 *   <li>方法名仍是 {@code tesselate}，前两个参数（{@code BlockAndTintGetter}, {@code BlockPos}）
 *       与后两个（{@code BlockState}, {@code FluidState}）一字未变；
 *       唯一「搬家」的类型是 {@code BlockAndTintGetter}：26.1.2 把它从
 *       {@code net.minecraft.world.level} 挪到了 {@code net.minecraft.client.renderer.block}
 *       （与 FluidRenderer 同包）；</li>
 *   <li>第三个参数由 {@code com.mojang.blaze3d.vertex.VertexConsumer} 换成
 *       {@link FluidRenderer.Output}（一个新的「按层取 VertexConsumer」接口，
 *       {@code getBuilder(ChunkSectionLayer)}，见 FluidRenderer.java:440-441）——
 *       那是 26.1.2 里「一层流体 → 一个顶点缓冲」的新抽象，与本补丁无关。</li>
 * </ul>
 * <p>调用方仍是区块网格构建（{@code SectionCompiler.java:103}），与 1.21.1 的位置一致，
 * 所以「区块重建时生效」的既有语义不变。
 *
 * <p>只在黑球内部生效：黑球外的水照常渲染。{@code require = 0} 保证签名有出入时
 * 静默失效、不会崩游戏。
 */
@Mixin(FluidRenderer.class)
public abstract class BlackHoleFluidMixin {

    @Inject(method = "tesselate", at = @At("HEAD"), cancellable = true, require = 0)
    private void fullfunny$skipFluidInsideHole(BlockAndTintGetter level,
                                               BlockPos pos,
                                               FluidRenderer.Output output,
                                               BlockState blockState,
                                               FluidState fluidState,
                                               CallbackInfo ci) {
        if (fullfunny$insideHole(pos)) {
            ci.cancel();
        }
    }

    private static boolean fullfunny$insideHole(BlockPos pos) {
        double px = pos.getX() + 0.5D;
        double py = pos.getY() + 0.5D;
        double pz = pos.getZ() + 0.5D;
        for (BlackHoleEntity hole : BlackHoleCache.holes()) {
            double radius = hole.getRenderRadius();
            if (radius <= 0.0D) continue;
            double dx = px - hole.getX();
            double dy = py - (hole.getY() + hole.getBbHeight() * 0.5D);
            double dz = pz - hole.getZ();
            if (dx * dx + dy * dy + dz * dz <= radius * radius) {
                return true;
            }
        }
        return false;
    }
}
