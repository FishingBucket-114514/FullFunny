package full_funny.client;

import java.util.HashMap;
import java.util.Map;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;

import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

/**
 * 通用渲染小工具（26.1.2 版）。
 *
 * <h2>26.1.2 渲染系统重写后的对应关系</h2>
 * <ul>
 *   <li>{@code ResourceLocation} → {@link Identifier}。</li>
 *   <li>{@code GlStateManager._enableBlend / _depthMask / blendFuncSeparate}、
 *       {@code RenderSystem.setShader / setShaderTexture / setShaderColor} 全部不存在了：
 *       混合、深度测试、深度写、剔除现在都<b>固化在 {@code RenderPipeline} 里</b>，
 *       由 {@link RenderType}（pipeline + 贴图绑定）决定，绘制期没法再改。</li>
 *   <li>{@code Tesselator + BufferUploader.drawWithShader(builder.buildOrThrow())} →
 *       {@link MultiBufferSource#immediate} 取 {@code VertexConsumer}，最后 {@code endBatch()}
 *       内部走 {@code RenderType#draw(MeshData)}。</li>
 *   <li>原版 {@code getTimeOfDay / getMoonPhase / getRainLevel} 这套天色读数现在由
 *       {@code SkyRenderState}（{@code LevelRenderState#skyRenderState}）提供，
 *       从事件里直接取即可，不再需要 partialTick。</li>
 * </ul>
 *
 * <p>公共方法名与参数保持 1.21.1 的形状（只是 {@code ResourceLocation} → {@code Identifier}）；
 * 新增 {@link #celestialRenderType(Identifier)} 之类的私有工具。
 */
public class RenderUtils {
	public static final Identifier SUN_LOCATION = Identifier.withDefaultNamespace("textures/environment/sun.png");
	public static final Identifier MOON_LOCATION = Identifier.withDefaultNamespace("textures/environment/moon_phases.png");

	/** 一次性立即模式缓冲的大小（4 个四边形足够，留点余量）。 */
	private static final int BUFFER_SIZE = 4096;

	/**
	 * 日月用的管线：原版 {@code core/position_tex_color} 着色器 + 加法混合
	 * （{@code SRC_ALPHA, ONE, ONE, ZERO} —— 与 1.21.1 里
	 * {@code blendFuncSeparate(SRC_ALPHA, ONE, ONE, ZERO)} 完全一致），
	 * 顶点格式用 {@code POSITION_TEX_COLOR} 以便把「雨天变暗」的 alpha 写进顶点色。
	 */
	private static final RenderPipeline CELESTIAL_ALPHA_PIPELINE = RenderPipeline
			.builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("full_funny", "pipeline/celestial_alpha"))
			.withVertexShader("core/position_tex_color")
			.withFragmentShader("core/position_tex_color")
			.withSampler("Sampler0")
			.withColorTargetState(new ColorTargetState(BlendFunction.OVERLAY))
			.withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
			.build();

	/**
	 * 天空盒用的管线：原版 {@code end_sky}（{@code core/position_tex_color} + 常规 alpha 混合
	 * {@code SRC_ALPHA, ONE_MINUS_SRC_ALPHA} —— 与 1.21.1 的 {@code defaultBlendFunc()} 一致）。
	 */
	private static final RenderPipeline SKYBOX_PIPELINE = RenderPipelines.END_SKY;

	/** 按贴图缓存 RenderType（RenderType 没有 equals，必须复用同一个实例）。 */
	private static final Map<Identifier, RenderType> CELESTIAL_TYPES = new HashMap<>();
	private static final Map<Identifier, RenderType> SKYBOX_TYPES = new HashMap<>();

	public static void swapVanillaTexture(Identifier original, Identifier replacement) {
		TextureManager textureManager = Minecraft.getInstance().getTextureManager();
		// 1.21.1 里是 new SimpleTexture(replacement).bind() 强制加载，再 register(original, tex)；
		// 26.1.2 的 AbstractTexture 没有 bind()，registerAndLoad(槽位, 贴图) 一次做完「加载 + 注册」，
		// 贴图内容仍从 replacement（SimpleTexture 自己的 resourceId）读，只是注册在 original 这个槽位上。
		textureManager.registerAndLoad(original, new SimpleTexture(replacement));
	}

	public static void renderCustomSun(RenderLevelStageEvent event, Identifier texture) {
		PoseStack posestack = event.getPoseStack();
		// 旧：1.0F - level.getRainLevel(partialTick) / level.getTimeOfDay(partialTick) * 360°
		// 新：SkyRenderState 已经算好了同样的两个量（rainBrightness 就是 1 - rainLevel，
		//     sunAngle 是弧度制，等于旧的 timeOfDay * 360°）
		SkyRenderState sky = event.getLevelRenderState().skyRenderState;
		float f11 = sky.rainBrightness;
		float sunAngle = sky.sunAngle;

		posestack.pushPose();
		posestack.mulPose(event.getModelViewMatrix());
		posestack.mulPose(Axis.YP.rotationDegrees(-90.0F));
		posestack.mulPose(Axis.XP.rotation(sunAngle));

		RenderType renderType = celestialRenderType(texture);
		try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(BUFFER_SIZE)) {
			MultiBufferSource.BufferSource bufferSource = MultiBufferSource.immediate(byteBuffer);
			VertexConsumer bufferbuilder = bufferSource.getBuffer(renderType);
			PoseStack.Pose pose = posestack.last();
			float f12 = 30.0F;
			// 旧代码的 setShaderColor(1,1,1,f11) 现在写成顶点颜色的 alpha（管线是 PER_VERTEX 乘算）
			bufferbuilder.addVertex(pose, -f12, 100.0F, -f12).setUv(0.0F, 0.0F).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, f12, 100.0F, -f12).setUv(1.0F, 0.0F).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, f12, 100.0F, f12).setUv(1.0F, 1.0F).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, -f12, 100.0F, f12).setUv(0.0F, 1.0F).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferSource.endBatch();
		}
		posestack.popPose();
	}

	public static void renderCustomMoon(RenderLevelStageEvent event, Identifier texture) {
		PoseStack posestack = event.getPoseStack();
		SkyRenderState sky = event.getLevelRenderState().skyRenderState;
		float f11 = sky.rainBrightness;
		float sunAngle = sky.sunAngle;

		posestack.pushPose();
		posestack.mulPose(event.getModelViewMatrix());
		posestack.mulPose(Axis.YP.rotationDegrees(-90.0F));
		posestack.mulPose(Axis.XP.rotation(sunAngle));

		// 旧：level.getMoonPhase()（0..7），拆成 4 列 × 2 行取月相图集的一格
		int k = sky.moonPhase.index();
		int l = k % 4;
		int i1 = k / 4 % 2;
		float f13 = (float) (l + 0) / 4.0F;
		float f14 = (float) (i1 + 0) / 2.0F;
		float f15 = (float) (l + 1) / 4.0F;
		float f16 = (float) (i1 + 1) / 2.0F;

		RenderType renderType = celestialRenderType(texture);
		try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(BUFFER_SIZE)) {
			MultiBufferSource.BufferSource bufferSource = MultiBufferSource.immediate(byteBuffer);
			VertexConsumer bufferbuilder = bufferSource.getBuffer(renderType);
			PoseStack.Pose pose = posestack.last();
			float f12 = 20.0F;
			bufferbuilder.addVertex(pose, -f12, -100.0F, f12).setUv(f15, f16).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, f12, -100.0F, f12).setUv(f13, f16).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, f12, -100.0F, -f12).setUv(f13, f14).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferbuilder.addVertex(pose, -f12, -100.0F, -f12).setUv(f15, f14).setColor(1.0F, 1.0F, 1.0F, f11);
			bufferSource.endBatch();
		}
		posestack.popPose();
	}

	public static void renderCustomSkybox(RenderLevelStageEvent event, Identifier texture, int color, float alpha) {
		PoseStack poseStack = event.getPoseStack();
		poseStack.pushPose();
		poseStack.mulPose(event.getModelViewMatrix());
		int[] rgb = getRGB(color);
		// 旧：RenderSystem.setShaderColor(rgb/255, alpha) 乘在采样颜色上 ⇒ 现在写进顶点色
		int vertexColor = packColor(rgb[0], rgb[1], rgb[2], Math.round(alpha * 255.0F));
		RenderType renderType = skyboxRenderType(texture);
		float distance = 100.0F;
		float size = 100.0F;
		try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(BUFFER_SIZE)) {
			MultiBufferSource.BufferSource bufferSource = MultiBufferSource.immediate(byteBuffer);
			VertexConsumer buffer = bufferSource.getBuffer(renderType);
			renderSkyboxQuad(buffer, poseStack, vertexColor, -size, distance, -size, 1.0F / 4.0F, 1.0F / 3.0F, size, distance, -size, 2.0F / 4.0F, 1.0F / 3.0F, size, distance, size, 2.0F / 4.0F, 0.0F, -size, distance, size, 1.0F / 4.0F, 0.0F);
			renderSkyboxQuad(buffer, poseStack, vertexColor, -size, -distance, -size, 1.0F / 4.0F, 2.0F / 3.0F, -size, -distance, size, 1.0F / 4.0F, 3.0F / 3.0F, size, -distance, size, 2.0F / 4.0F, 3.0F / 3.0F, size, -distance, -size, 2.0F / 4.0F, 2.0F / 3.0F);
			renderSkyboxQuad(buffer, poseStack, vertexColor, -distance, -size, size, 0.0F, 2.0F / 3.0F, -distance, -size, -size, 1.0F / 4.0F, 2.0F / 3.0F, -distance, size, -size, 1.0F / 4.0F, 1.0F / 3.0F, -distance, size, size, 0.0F, 1.0F / 3.0F);
			renderSkyboxQuad(buffer, poseStack, vertexColor, -size, -size, -distance, 1.0F / 4.0F, 2.0F / 3.0F, size, -size, -distance, 2.0F / 4.0F, 2.0F / 3.0F, size, size, -distance, 2.0F / 4.0F, 1.0F / 3.0F, -size, size, -distance, 1.0F / 4.0F, 1.0F / 3.0F);
			renderSkyboxQuad(buffer, poseStack, vertexColor, distance, -size, -size, 2.0F / 4.0F, 2.0F / 3.0F, distance, -size, size, 3.0F / 4.0F, 2.0F / 3.0F, distance, size, size, 3.0F / 4.0F, 1.0F / 3.0F, distance, size, -size, 2.0F / 4.0F, 1.0F / 3.0F);
			renderSkyboxQuad(buffer, poseStack, vertexColor, size, -size, distance, 3.0F / 4.0F, 2.0F / 3.0F, -size, -size, distance, 4.0F / 4.0F, 2.0F / 3.0F, -size, size, distance, 4.0F / 4.0F, 1.0F / 3.0F, size, size, distance, 3.0F / 4.0F, 1.0F / 3.0F);
			bufferSource.endBatch();
		}
		poseStack.popPose();
	}

	private static void renderSkyboxQuad(VertexConsumer buffer, PoseStack poseStack, int vertexColor, float x1, float y1, float z1, float u1, float v1, float x2, float y2, float z2, float u2, float v2, float x3, float y3, float z3, float u3, float v3, float x4,
			float y4, float z4, float u4, float v4) {
		PoseStack.Pose pose = poseStack.last();
		buffer.addVertex(pose, x1, y1, z1).setUv(u1, v1).setColor(vertexColor);
		buffer.addVertex(pose, x2, y2, z2).setUv(u2, v2).setColor(vertexColor);
		buffer.addVertex(pose, x3, y3, z3).setUv(u3, v3).setColor(vertexColor);
		buffer.addVertex(pose, x4, y4, z4).setUv(u4, v4).setColor(vertexColor);
	}

	/** 日月四边形用的 RenderType（{@link #CELESTIAL_ALPHA_PIPELINE} + 指定贴图）。 */
	private static RenderType celestialRenderType(Identifier texture) {
		return CELESTIAL_TYPES.computeIfAbsent(texture, key -> RenderType.create(
				"full_funny_celestial",
				RenderSetup.builder(CELESTIAL_ALPHA_PIPELINE)
						.withTexture("Sampler0", key)
						.createRenderSetup()));
	}

	/** 天空盒四边形用的 RenderType（{@link #SKYBOX_PIPELINE} + 指定贴图）。 */
	private static RenderType skyboxRenderType(Identifier texture) {
		return SKYBOX_TYPES.computeIfAbsent(texture, key -> RenderType.create(
				"full_funny_skybox",
				RenderSetup.builder(SKYBOX_PIPELINE)
						.withTexture("Sampler0", key)
						.createRenderSetup()));
	}

	/** 三个 0..255 分量打包成 ARGB。 */
	private static int packColor(int red, int green, int blue, int alpha) {
		return ((alpha & 0xFF) << 24) | ((red & 0xFF) << 16) | ((green & 0xFF) << 8) | (blue & 0xFF);
	}

	public static int[] getRGB(int hexColor) {
		int[] rgb = new int[3];
		rgb[0] = (hexColor >> 16) & 0xFF;
		rgb[1] = (hexColor >> 8) & 0xFF;
		rgb[2] = hexColor & 0xFF;
		return rgb;
	}
}
