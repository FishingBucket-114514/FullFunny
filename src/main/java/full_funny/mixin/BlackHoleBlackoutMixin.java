package full_funny.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.state.level.CameraRenderState;

import org.joml.Matrix4fc;
import org.joml.Vector4f;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.client.BlackHoleCache;
import full_funny.entity.BlackHoleEntity;

/**
 * 玩家在黑洞内部时，除 HUD/GUI 外什么都看不见 —— 只有纯黑的"天空盒"。
 *
 * <p>做法：相机位于某个黑洞的黑球内部时，直接把<b>整个世界渲染</b>跳过，
 * 这样地形、实体、粒子、流体、天气、天空一次性全部消失，而 HUD/物品栏/GUI 照常绘制
 *（它们在 {@code GameRenderer#render} 里世界渲染之后单独走 GUI 通道，不受影响）。
 *
 * <h2>26.1.2 的签名变化</h2>
 * {@code LevelRenderer#renderLevel} 仍然存在（{@code build2612/src2612/net/minecraft/client/
 * renderer/LevelRenderer.java:465}），但参数从 1.21.1 的三四个变成 9 个 —— 26.1.2 把它改成了
 * 「先组一个 frame graph，再执行」：{@code GraphicsResourceAllocator, DeltaTracker,
 * boolean renderOutline, CameraRenderState, Matrix4fc modelViewMatrix, GpuBufferSlice terrainFog,
 * Vector4f fogColor, boolean shouldRenderSky, ChunkSectionsToRender}。
 * 注入点（HEAD + cancel）与 1.21.1 完全相同，参数表按新签名逐个对齐。
 *
 * <h2>为什么删掉了 {@code RenderSystem.clearColor / clear}</h2>
 * 26.1.2 的 {@code RenderSystem} 里已经没有这两个方法（{@code com.mojang.blaze3d.systems.RenderSystem}
 * 只剩管线/缓冲/UBO 那一套），但<b>这一步本来就是冗余的</b>：
 * {@code GameRenderer#render} 在调 {@code renderLevel} <b>之前</b>就已经用
 * {@code createCommandEncoder().clearColorAndDepthTextures(mainRenderTarget.getColorTexture(),
 * guiRenderState.clearColorOverride, ...)} 把主目标清成 clearColor（默认 0 = 透明黑）
 * （{@code GameRenderer.java:434-439}），GUI 之前还会再清一次深度（:470）。
 * 所以「取消 renderLevel」本身留下的就是一块干净的黑色背景，一个像素的世界都没画 ——
 * 与 1.21.1「清黑 + 取消世界渲染」等价，且不用自己碰 GPU 命令编码器。
 *
 * <p>这是"世界层"的做法，不叠加全屏后处理层，因此对光影包的影响仅限于"世界通道不执行"。
 * {@code require = 0}：签名有出入时静默失效，不会崩游戏。
 */
@Mixin(LevelRenderer.class)
public abstract class BlackHoleBlackoutMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true, require = 0)
    private void fullfunny$blackoutInsideHole(GraphicsResourceAllocator resourceAllocator,
                                              DeltaTracker deltaTracker,
                                              boolean renderOutline,
                                              CameraRenderState cameraState,
                                              Matrix4fc modelViewMatrix,
                                              GpuBufferSlice terrainFog,
                                              Vector4f fogColor,
                                              boolean shouldRenderSky,
                                              ChunkSectionsToRender chunkSectionsToRender,
                                              CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) return;

        // 相机位置直接从本帧的 camera render state 取（1.21.1 版是
        // mc.gameRenderer.getMainCamera().getPosition()，同一个值；26.1.2 里
        // Camera#getPosition() 已改名 position()，这里连取都不用取了）。
        for (BlackHoleEntity hole : BlackHoleCache.holes()) {
            double radius = hole.getRenderRadius();
            if (radius <= 0.0D) continue;
            double dx = cameraState.pos.x - hole.getX();
            double dy = cameraState.pos.y - (hole.getY() + hole.getBbHeight() * 0.5D);
            double dz = cameraState.pos.z - hole.getZ();
            if (dx * dx + dy * dy + dz * dz <= radius * radius) {
                ci.cancel();   // 黑洞内部：整个世界通道不执行（主目标此时已被清成纯黑）
                return;
            }
        }
    }
}
