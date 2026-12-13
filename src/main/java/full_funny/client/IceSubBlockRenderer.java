package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent;

import full_funny.FullFunnyMod;
import full_funny.entity.IceEntity;

/**
 * 让冰弹看起来是"冰块模型包着 SubBlock 物品模型"。
 *
 * <p>为什么不写自定义 EntityRenderer：ICE 的渲染器由 MCreator 生成的
 * {@code FullFunnyModEntityRenderers} 注册（那个文件每次生成代码都会被重写成
 * {@code ThrownItemRenderer::new}，模板里也没有 user code block，改不进去）。
 * 所以这里在实体提交阶段之后再补画一层，完全不碰 MCreator 管理的文件。
 *
 * <h2>位置是怎么对齐的</h2>
 * 冰块本体由 {@code ThrownItemRenderer} 画：实体位移 → {@code camera.orientation}
 * → display transform（GROUND：T(0,3/16,0)·S(1/4)）→ 模型自身的居中。
 * 这里把同一套 display transform 交给 {@link ItemStackRenderState} 去 apply，
 * <b>再</b>在它外面缩 0.75 倍，于是内嵌物品与冰块同心、大小正好是 0.75 倍。
 *
 * <h2>26.1.2 渲染系统重写后的写法</h2>
 * <ul>
 *   <li>{@code RenderLevelStageEvent.Stage.AFTER_ENTITIES} 这一套（Stage 枚举 +
 *       {@code getCamera()} + {@code getPartialTick()}）已经不存在。26.1.2 是"先抽取、
 *       后提交"的延迟渲染：实体在 {@code LevelRenderer#submitEntities} 里提交到
 *       {@code SubmitNodeCollector}，紧接着 NeoForge 抛
 *       {@link SubmitCustomGeometryEvent}。那就是"实体之后、真正绘制之前"的等价时机，
 *       而且它同时给出 {@link SubmitNodeCollector}（旧 API 里对应 {@code MultiBufferSource}）
 *       和关卡 {@code PoseStack}，正好够用。</li>
 *   <li>{@code ItemRenderer#renderStatic(...)} / {@code mc.getItemRenderer()} /
 *       {@code mc.renderBuffers().bufferSource()} 都不存在了。物品现在由
 *       {@link ItemModelResolver} 解析成 {@link ItemStackRenderState} 再
 *       {@code submit(...)} 提交；也不再需要手动 {@code endBatch()}。</li>
 *   <li>{@code RenderSystem.disableDepthTest()/enableDepthTest()} 不存在（深度状态固化在
 *       RenderPipeline 里，物品的 pipeline 由物品模型自己决定）。见
 *       {@link #SEE_THROUGH_ICE} 的 PORT-TODO。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class IceSubBlockRenderer {

    /** 内嵌物品相对冰块本体的缩放。 */
    private static final float SUB_BLOCK_SCALE = 0.75F;

    /**
     * 关掉深度测试，让物品透过不透明的冰块可见。
     *
     * <p>PORT-TODO(26.1.2)：26.1.2 把深度测试/深度写固化进 {@code RenderPipeline}，
     * 而物品的 pipeline 由物品模型（{@code BakedQuad.MaterialInfo#itemRenderType}）决定，
     * {@code ItemStackRenderState#submit} 这条路径上没有可插手的深度开关。
     * 想恢复"透过冰块看得见"的观感，只能改成自己用一条关掉深度测试的自定义 pipeline
     * 重新提交物品四边形（需要绕过 {@code ItemStackRenderState}）。当前保留常量与分支，
     * 但在 26.1.2 上 {@code true}/{@code false} 都走同一套绘制。
     */
    private static final boolean SEE_THROUGH_ICE = true;

    /** 关掉 {@link #SEE_THROUGH_ICE} 时用：把物品往镜头方向推，挤出冰块正面。 */
    private static final double FORWARD_OFFSET = 0.2D;

    @SubscribeEvent
    public static void onSubmitCustomGeometry(SubmitCustomGeometryEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;

        LevelRenderState levelRenderState = event.getLevelRenderState();
        CameraRenderState camera = levelRenderState.cameraRenderState;
        Vec3 cameraPos = camera.pos;
        float partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        PoseStack poseStack = event.getPoseStack();
        SubmitNodeCollector collector = event.getSubmitNodeCollector();
        ItemModelResolver itemModelResolver = mc.getItemModelResolver();

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof IceEntity ice)) continue;

            ItemStack subBlock = ice.getSubBlock();
            if (subBlock.isEmpty()) continue;

            // 与 LevelRenderer 提交实体时一致：世界坐标减去相机坐标做插值
            double ex = Mth.lerp(partialTick, ice.xOld, ice.getX()) - cameraPos.x;
            double ey = Mth.lerp(partialTick, ice.yOld, ice.getY()) - cameraPos.y;
            double ez = Mth.lerp(partialTick, ice.zOld, ice.getZ()) - cameraPos.z;

            poseStack.pushPose();
            poseStack.translate(ex, ey, ez);
            // ThrownItemRenderer 也是这么做的：实体提交时 poseStack 还没有相机旋转
            poseStack.mulPose(camera.orientation);

            if (!SEE_THROUGH_ICE) {
                Vec3 toCamera = cameraPos.subtract(ice.getX(), ice.getY(), ice.getZ());
                if (toCamera.lengthSqr() > 1.0E-6D) {
                    Vec3 offset = toCamera.normalize().scale(FORWARD_OFFSET);
                    poseStack.translate(offset.x, offset.y, offset.z);
                }
            }

            // 在 display transform 外面再缩 0.75 —— 与冰块同心
            poseStack.scale(SUB_BLOCK_SCALE, SUB_BLOCK_SCALE, SUB_BLOCK_SCALE);

            // GROUND = 与冰块本体完全相同的 display transform（由 ItemStackRenderState 内部 apply）
            ItemStackRenderState renderState = new ItemStackRenderState();
            itemModelResolver.updateForTopItem(renderState, subBlock, ItemDisplayContext.GROUND, level, null, ice.getId());

            int light = net.minecraft.client.renderer.LevelRenderer.getLightCoords(level, BlockPos.containing(ice.getLightProbePosition(partialTick)));
            renderState.submit(poseStack, collector, light, OverlayTexture.NO_OVERLAY, 0);

            poseStack.popPose();
        }
    }
}
