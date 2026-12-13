package full_funny.client;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

import full_funny.FullFunnyMod;
import full_funny.client.particle.SupernovaParticlePipelines;
import full_funny.entity.BlackHoleEntity;
import full_funny.init.FullFunnyModEntities;

/**
 * 黑洞的渲染：一个真正的 3D 球体模型，走正常的实体渲染路径。
 *
 * <h2>为什么改回实体渲染器</h2>
 * 之前的做法是"在 AFTER_PARTICLES 阶段画一个 billboard 平片，并临时关掉深度测试"，
 * 目的是"永远压在所有实体之上（除非隔着方块）"。代价是：
 * <ul>
 *   <li>平片不是一个真正的球，配合加法辉光看起来像贴纸；</li>
 *   <li>关掉深度测试 + 只对球心做一次射线检测，遮挡判断在边缘/半遮挡时是错的；</li>
 *   <li>它绕过了光影（Iris）的实体管线。</li>
 * </ul>
 * 现在按需求改成"像实体一样"：直接在实体渲染回调里画一个球，
 * <b>深度测试保持开启</b>，所以它会像任何实体那样被地形遮挡、也会正常挡住身后的东西。
 *
 * <h2>外形</h2>
 * 球体从任何角度看都是同一个形状，天然不需要 billboard。
 * 先画一层略大的、加法混合的白色球壳当外圈辉光（不写深度），
 * 再用纯黑实心球把中间盖掉（写深度）—— 结果就是"内部纯黑 + 外轮廓发光"的黑球。
 * 球面网格只在类加载时算一次，每帧只是按半径缩放后重新提交。
 *
 * <p>实体本身不参与碰撞（{@code canBeCollidedWith/isPickable/isPushable} 全为 false），
 * 所以可以直接穿过去。
 *
 * <h2>26.1.2 渲染系统重写后的写法</h2>
 * <ul>
 *   <li>{@code EntityRenderer<T, S extends EntityRenderState>}：渲染器不再有 {@code render(...)}
 *       与 {@code getTextureLocation(...)}，改成 {@link #createRenderState()} /
 *       {@link #extractRenderState} / {@link #submit}（延迟提交范式）。</li>
 *   <li>{@code GlStateManager}/{@code RenderSystem.enableBlend / depthMask / blendFunc} 全部不存在了。
 *       混合方式、深度测试、深度写、剔除都固化在 {@code RenderPipeline} 里，
 *       所以这里<b>建两条专用管线</b>（只借用原版 {@code core/position_color} 着色器）：
 *       辉光层 = 加法混合 + 不写深度；本体层 = 常规 alpha 混合 + 写深度。</li>
 *   <li>{@code Tesselator + BufferUploader.drawWithShader} → {@code submitCustomGeometry}
 *       （把顶点写进提交队列，由 26.1.2 的 feature renderer 统一画）。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class BlackHoleRenderer extends EntityRenderer<BlackHoleEntity, BlackHoleRenderer.BlackHoleRenderState> {

    /** 经线分段数。 */
    private static final int SEGMENTS = 32;
    /** 纬线分段数。 */
    private static final int RINGS = 16;

    /**
     * 外圈辉光球壳相对本体的半径倍数。
     * 注意：加法混合在明亮背景（天空、雪地）上很容易过曝成一大片纯白，
     * 所以这里只做薄薄一圈；想更粗更亮就调大这两个值。
     */
    private static final float CORONA_SCALE = 1.12F;
    /** 外圈辉光颜色与不透明度（白色）。 */
    private static final float GLOW_R = 1.0F;
    private static final float GLOW_G = 1.0F;
    private static final float GLOW_B = 1.0F;
    private static final float CORONA_ALPHA = 0.12F;

    /**
     * 辉光层管线：原版 {@code core/position_color} 着色器 + 加法混合
     * （{@code SRC_ALPHA, ONE} —— 与 1.21.1 的 {@code blendFunc(SRC_ALPHA, ONE)} 一致），
     * 深度测试开、深度写关（{@code _depthMask(false)}），两面都画（{@code disableCull}）。
     */
    private static final RenderPipeline CORONA_PIPELINE = buildSpherePipeline("black_hole_corona", true, false);
    /**
     * 本体层管线：<b>不开混合</b>（原代码用 {@code defaultBlendFunc()} + alpha=1.0 画纯黑，
     * 结果与「不混合、直接写黑」完全等价）、写深度。
     *
     * <p>「不混合」还有一个额外好处：{@code CustomFeatureRenderer} 按
     * {@code RenderType#hasBlending()} 把自定义几何分到「实体/不透明」与「半透明」两个批次，
     * 本体走不透明批、辉光走半透明批 ⇒ <b>本体一定先画、辉光后画</b>，
     * 排除了两条 RenderType 在同一个 HashMap 里顺序不定的问题
     * （本体写深度后，辉光被深度测试挡掉中心，只剩外轮廓发光，与 1.21.1 的观感一致）。
     */
    private static final RenderPipeline CORE_PIPELINE = buildSpherePipeline("black_hole_core", false, true);

    /**
     * <b>光影兼容</b>：改用原版 <b>公开静态</b> 管线
     * {@code RenderPipelines.DEBUG_FILLED_BOX}（{@code core/position_color} + 三角形/四边形，
     * 深度测试 LEQUAL、不写深度、无混合）。
     *
     * <p>为什么：自定义管线（{@code full_funny:pipeline/black_hole_core}）里的
     * <b>顶点格式 / 顶点模式由我们自己拼</b>，而 Iris 的顶点格式化只认它已经打过补丁的
     * 原版程序组合，遇到不认识的 {@code RenderPipeline} 会套用不上格式，几何体就被丢弃
     * ⇒ 开光影时黑洞模型整颗消失。借用原版管线则走的是 Iris 自己补丁过的
     * {@code core/position_color} 程序，能正常画出来。
     *
     * <p>不写深度的影响：辉光叠加时不会因为深度差被挡住，黑洞会显得更亮一点，
     * 但「不会整体消失」比「绝对深度顺序」重要得多。
     */
    private static final RenderPipeline CORE_PIPELINE_SHADERS = RenderPipelines.DEBUG_FILLED_BOX;

    /**
     * <b>光影兼容</b>的辉光管线：原版 {@code core/position_color} + 半透明混合，
     * 只改剔除/深度两项（Iris 认得的组合），同样避开自定义管线。
     *
     * <p>光影自己的粒子/几何分组会按材质 ID 决定去留，黑洞辉光同样不在任何
     * {@code *.properties} 名单里，所以 <b>不能</b>再依赖纯加法混合那一趟；
     * 这里用半透明（普通 alpha 混合）保证在不改光影包的情况下至少能看到外壳辉光。
     */
    private static final RenderPipeline CORONA_PIPELINE_SHADERS = RenderPipeline
            .builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "pipeline/black_hole_corona_shaders"))
            .withVertexShader("core/position_color")
            .withFragmentShader("core/position_color")
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
            .withCull(false)
            .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
            .build();

    private static final RenderType CORONA_RENDER_TYPE = RenderType.create(
            "full_funny_black_hole_corona", RenderSetup.builder(CORONA_PIPELINE).createRenderSetup());
    private static final RenderType CORE_RENDER_TYPE = RenderType.create(
            "full_funny_black_hole_core", RenderSetup.builder(CORE_PIPELINE).createRenderSetup());

    /** 光影下的本体渲染类型（原版管线）。 */
    private static final RenderType CORE_RENDER_TYPE_SHADERS = RenderType.create(
            "full_funny_black_hole_core_shaders", RenderSetup.builder(CORE_PIPELINE_SHADERS).createRenderSetup());
    /** 光影下的辉光渲染类型。 */
    private static final RenderType CORONA_RENDER_TYPE_SHADERS = RenderType.create(
            "full_funny_black_hole_corona_shaders", RenderSetup.builder(CORONA_PIPELINE_SHADERS).createRenderSetup());

    /** 单位球三角网格（每 3 个 float 一个顶点），类加载时构造一次。 */
    private static final float[] UNIT_SPHERE = buildUnitSphere();

    public BlackHoleRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(FullFunnyModEntities.BLACK_HOLE.get(), BlackHoleRenderer::new);
    }

    @Override
    public BlackHoleRenderState createRenderState() {
        return new BlackHoleRenderState();
    }

    /**
     * 关掉视锥剔除。
     *
     * <p>黑洞实体的碰撞箱是 {@code sized(0.0F, 0.0F)}（它是个"视觉/逻辑点"），
     * 26.1.2 的 {@code EntityRenderer#shouldRender} 在包围盒尺寸为 0 时会退化成
     * 「以实体为中心 ±2 格」的小盒子；黑洞真正半径 1.5~几十格，屏幕边缘稍微一转
     * 这个 2 格小盒子就出了视锥 ⇒ 整颗球被剔除，观感就是「模型变得特别小 / 看不见」。
     *
     * <p>这里改成不受剔除影响：黑洞半径本来就有上限，多画一点代价可以忽略。
     */
    @Override
    protected boolean affectedByCulling(BlackHoleEntity entity) {
        return false;
    }

    @Override
    public void extractRenderState(BlackHoleEntity entity, BlackHoleRenderState state, float partialTicks) {
        super.extractRenderState(entity, state, partialTicks);
        state.renderRadius = entity.getRenderRadius();
    }

    @Override
    public void submit(BlackHoleRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, CameraRenderState camera) {
        float radius = state.renderRadius;
        if (radius <= 0.0F) return;

        // 深度测试保持开启：埋在方块里的部分会被地形正常挡住（就像任何实体一样）

        // 开光影时换成「原版公开管线」的两条 RenderType（见 CORE_PIPELINE_SHADERS 注释）：
        // 自定义管线里的顶点格式/顶点模式 Iris 认不出来，整颗球会被丢弃 ⇒ 模型消失。
        boolean shaders = SupernovaParticlePipelines.shadersInUse();
        RenderType coronaType = shaders ? CORONA_RENDER_TYPE_SHADERS : CORONA_RENDER_TYPE;
        RenderType coreType = shaders ? CORE_RENDER_TYPE_SHADERS : CORE_RENDER_TYPE;

        // ---- 外圈辉光：略大的白色球壳，加法混合、不写深度 ----
        poseStack.pushPose();
        poseStack.scale(radius * CORONA_SCALE, radius * CORONA_SCALE, radius * CORONA_SCALE);
        submitNodeCollector.submitCustomGeometry(poseStack, coronaType,
                (pose, buffer) -> emitSphere(buffer, pose, GLOW_R, GLOW_G, GLOW_B, CORONA_ALPHA));
        poseStack.popPose();

        // ---- 本体：纯黑实心球，写深度 ----
        // 写深度有两个作用：① 它是"实心"的，能正常挡住身后的东西；
        // ② 前面的地形/实体也能正常挡住它（被埋住的那半边不会画出来）。
        poseStack.pushPose();
        poseStack.scale(radius, radius, radius);
        submitNodeCollector.submitCustomGeometry(poseStack, coreType,
                (pose, buffer) -> emitSphere(buffer, pose, 0.0F, 0.0F, 0.0F, 1.0F));
        poseStack.popPose();

        super.submit(state, poseStack, submitNodeCollector, camera);
    }

    /** 生成三角形球体管线（只借用原版 {@code core/position_color} 着色器，不新增着色器资源）。 */
    private static RenderPipeline buildSpherePipeline(String name, boolean additiveBlend, boolean writeDepth) {
        RenderPipeline.Builder builder = RenderPipeline.builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "pipeline/" + name))
                .withVertexShader("core/position_color")
                .withFragmentShader("core/position_color")
                .withVertexFormat(DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.TRIANGLES)
                .withCull(false) // 两面都画，免得绕序问题让球缺一块
                .withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, writeDepth));
        if (additiveBlend) {
            builder = builder.withColorTargetState(new ColorTargetState(BlendFunction.OVERLAY));
        }
        // 不加 withColorTargetState ⇒ 默认 ColorTargetState.DEFAULT（无混合 = 不透明）
        return builder.build();
    }

    /** 生成单位球的三角形顶点表（两圈之间每个格子拆成 2 个三角形）。 */
    private static float[] buildUnitSphere() {
        float[] data = new float[RINGS * SEGMENTS * 6 * 3];
        int i = 0;
        for (int ring = 0; ring < RINGS; ring++) {
            double phi0 = Math.PI * ring / RINGS;
            double phi1 = Math.PI * (ring + 1) / RINGS;
            for (int seg = 0; seg < SEGMENTS; seg++) {
                double th0 = Math.PI * 2.0D * seg / SEGMENTS;
                double th1 = Math.PI * 2.0D * (seg + 1) / SEGMENTS;

                float x00 = (float) (Math.sin(phi0) * Math.cos(th0));
                float y00 = (float) Math.cos(phi0);
                float z00 = (float) (Math.sin(phi0) * Math.sin(th0));

                float x01 = (float) (Math.sin(phi0) * Math.cos(th1));
                float y01 = (float) Math.cos(phi0);
                float z01 = (float) (Math.sin(phi0) * Math.sin(th1));

                float x10 = (float) (Math.sin(phi1) * Math.cos(th0));
                float y10 = (float) Math.cos(phi1);
                float z10 = (float) (Math.sin(phi1) * Math.sin(th0));

                float x11 = (float) (Math.sin(phi1) * Math.cos(th1));
                float y11 = (float) Math.cos(phi1);
                float z11 = (float) (Math.sin(phi1) * Math.sin(th1));

                i = put(data, i, x00, y00, z00);
                i = put(data, i, x10, y10, z10);
                i = put(data, i, x11, y11, z11);

                i = put(data, i, x00, y00, z00);
                i = put(data, i, x11, y11, z11);
                i = put(data, i, x01, y01, z01);
            }
        }
        return data;
    }

    private static int put(float[] data, int index, float x, float y, float z) {
        data[index] = x;
        data[index + 1] = y;
        data[index + 2] = z;
        return index + 3;
    }

    /** 把单位球按给定颜色写进 buffer（矩阵里已经带了半径缩放）。 */
    private static void emitSphere(VertexConsumer buffer, PoseStack.Pose pose,
                                   float red, float green, float blue, float alpha) {
        for (int i = 0; i < UNIT_SPHERE.length; i += 3) {
            buffer.addVertex(pose, UNIT_SPHERE[i], UNIT_SPHERE[i + 1], UNIT_SPHERE[i + 2])
                    .setColor(red, green, blue, alpha);
        }
    }

    /** 黑洞的渲染状态：26.1.2 下实体数据要先抽到 RenderState 里，渲染阶段只读它。 */
    public static class BlackHoleRenderState extends EntityRenderState {
        /** 本体半径（<= 0 表示这一帧不画）。 */
        public float renderRadius;
    }
}
