package full_funny.mixin;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.EntityType;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import full_funny.entity.BlackHoleEntity;

/**
 * 被黑洞吸进去的实体（生物、掉落方块、物品…）越靠近中心越小，被完全包裹时（服务端）卸载。
 *
 * <h2>26.1.2 的注入点变化</h2>
 * 1.21.1 的 {@code EntityRenderDispatcher#render(Entity, double,double,double, float,float,
 * PoseStack, MultiBufferSource, int)} 已经不存在：实体渲染拆成了
 * <b>「提取 render state」→「提交绘制」</b>两段。26.1.2 的唯一入口是
 * {@code EntityRenderDispatcher#submit(EntityRenderState, CameraRenderState, double,double,double,
 * PoseStack, SubmitNodeCollector)}（EntityRenderDispatcher.java:147-159），它在
 * {@code poseStack.translate(实体位置)} 之后调用 {@code EntityRenderer#submit(...)}。
 *
 * <p>所以本 mixin 仍然插在「<b>正好在调用渲染器之前</b>」那一点（INVOKE
 * {@code EntityRenderer#submit}），此时 poseStack 已经平移到实体自身原点、
 * 尚未被实体渲染器内部改写 —— 与 1.21.1 的注入时机逐字对应，
 * 因此在同一个位置 {@code scale} 就仍然是「以实体自身为原点缩小」，对所有实体类型通用。
 *
 * <p><b>为什么不能改成 {@code @Mixin(EntityRenderer)} 注入 {@code submit} 的 HEAD</b>：
 * 每个具体渲染器（{@code LivingEntityRenderer} 等）都覆写了 {@code submit}，
 * 注入基类只会对「不覆写、或调 super」的渲染器生效，覆盖面完全不对。
 *
 * <h2>参数来源的等价替换（Entity → EntityRenderState）</h2>
 * <ul>
 *   <li>{@code entity.getX/getY/getZ} → {@code state.x/y/z}（{@code EntityRenderer#extractRenderState}
 *       里就是 {@code Mth.lerp(partialTick, xOld, getX())} 填进去的，EntityRenderer.java:175-177）；</li>
 *   <li>{@code entity.getBbHeight()} → {@code state.boundingBoxHeight}（同处 :182）；</li>
 *   <li>{@code entity instanceof LightningBolt} → {@code state.entityType == EntityType.LIGHTNING_BOLT}
 *       （{@code state.entityType} 在 :174 由 {@code entity.getType()} 填充）。</li>
 * </ul>
 * <p>1.21.1 版里还有一条 {@code if (entity instanceof BlackHoleEntity) return;}：黑洞实体
 * 在 {@code FullFunnyModEntityRenderers} 里<b>没有注册任何 EntityRenderer</b>，因此它根本不会
 * 走到 {@code EntityRenderDispatcher#submit}（渲染走的是独立的 {@code BlackHoleRenderer} 自绘通道），
 * 这条判断在 26.1.2 的 render-state 范式下既无对应物、也无必要，故略去。
 *
 * <p>缩放曲线<b>一个数都没改</b>：{@code (dist / denom)²}，{@code denom = max(range*0.6, 2.0)}，
 * 下限 0.05；闪电缩到 0.001（黑洞内部看不见闪电）。
 *
 * <p>注入用 {@code require = 0}：万一将来原版的调用点变了，这个 mixin 会静默失效
 * （只是动画没了），而**不会让游戏启动崩溃**。
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class BlackHoleEntityScaleMixin {

    @Inject(
        method = "submit",
        require = 0,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
        )
    )
    private void fullfunny$shrinkInsideBlackHole(EntityRenderState state, CameraRenderState camera,
                                                 double x, double y, double z, PoseStack poseStack,
                                                 SubmitNodeCollector submitNodeCollector,
                                                 CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;

        // ★ 黑洞内部不出现闪电：雷暴时闪电实体缩到几乎为零（不可见）
        if (state.entityType == EntityType.LIGHTNING_BOLT) {
            poseStack.scale(0.001F, 0.001F, 0.001F);
            return;
        }

        // ★★ 修复「黑洞模型非常小」：黑洞实体自己也会走 EntityRenderer#submit
        //   （BlackHoleRenderer），而 BlackHoleCache 扫到的黑洞里就包含它本身 ——
        //   它会以"距离 0"命中下面的缩放分支，被压到 0.05 倍，于是黑球小得几乎看不见。
        //   （旧注释说"黑洞没有注册渲染器所以不会走到这里"，那是 1.21.1 的情况。）
        if (state.entityType == full_funny.init.FullFunnyModEntities.BLACK_HOLE.get()) {
            return;
        }

        for (BlackHoleEntity hole : full_funny.client.BlackHoleCache.holes()) {
            float radius = hole.getRenderRadius();
            if (radius <= 0.0F || !hole.isAlive()) continue;

            double dx = state.x - hole.getX();
            double dy = state.y - hole.getY();
            double dz = state.z - hole.getZ();
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

            // 缩放范围与 1.21.1 同一个公式：吸引半径 × 0.6（R=1.5 时约 9 格、下限 2 格），
            // 让实体在飞进来的整段路上都在变小，而不是进了半径才缩、一两 tick 就看不见了。
            double denom = Math.max(full_funny.client.BlackHoleCache.rangeOf(hole) * 0.6D, 2.0D);
            double ratio = Math.min(1.0D, dist / denom);
            float scale = (float) Math.max(0.05D, ratio * ratio);
            if (scale < 0.995F) {
                // 以实体身体中心为缩放原点，避免缩小过程中整体往脚下/侧面飘
                double half = Math.max(state.boundingBoxHeight * 0.5D, 0.1D);
                poseStack.translate(0.0D, half, 0.0D);
                poseStack.scale(scale, scale, scale);
                poseStack.translate(0.0D, -half, 0.0D);
            }
            return;
        }
    }
}
