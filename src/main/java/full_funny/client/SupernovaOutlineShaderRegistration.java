package full_funny.client;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.pipeline.PipelineModifier;
import net.neoforged.neoforge.client.pipeline.RegisterPipelineModifiersEvent;

import full_funny.FullFunnyMod;

/**
 * <b>标组轮廓两个自定义着色器的注册</b>（必须挂在 <b>MOD 总线</b>上）。
 *
 * <h2>26.1.2 的着色器模型（和 1.21.1 完全不同，改之前先读）</h2>
 * 1.21.1 里一个核心着色器 = {@code assets/<ns>/shaders/core/<name>.json}（声明 samplers /
 * uniforms）+ {@code .vsh} + {@code .fsh}，用 {@code RegisterShadersEvent} 交给
 * {@code ShaderInstance}。26.1.2 把这一整套删了：
 * <ul>
 *   <li><b>没有 core shader json</b>：{@code shaders/core/*.json} 连解析器都不存在
 *       （{@code ShaderManager} 只收 {@code .vsh}/{@code .fsh}/{@code .glsl} 与
 *       {@code post_effect/*.json}；核对过 26.1.2 的 jar：{@code assets/minecraft/pipelines/}
 *       一个文件都没有，管线全部在 {@link RenderPipelines} 里用 Java 建）。</li>
 *   <li>samplers / uniforms / 顶点格式 / 深度 / 混合 全部搬到 <b>RenderPipeline</b> 上声明；
 *       GLSL 里只留 {@code uniform sampler2D X} 和 {@code #moj_import <minecraft:xxx.glsl>}
 *       引入的 <b>std140 UBO</b>（{@code DynamicTransforms} 里有 ModelViewMat / ColorModulator，
 *       {@code Projection} 里有 ProjMat）。</li>
 *   <li>mod 自己的管线用 {@link RegisterRenderPipelinesEvent}（MOD 总线）注册到
 *       {@code RenderPipelines.PIPELINES_BY_LOCATION}，资源管理器加载时统一预编译。</li>
 *   <li>想给<b>原版已有管线</b>换着色器 / 加深度测试，用 NeoForge 的
 *       {@link PipelineModifier}（{@link RegisterPipelineModifiersEvent} 注册，
 *       {@code RenderSystem.renderWithPipelineModifier} 限定作用域）。</li>
 * </ul>
 *
 * <h2>两个着色器在 26.1.2 里怎么落地</h2>
 * <ul>
 *   <li><b>supernova_outline（捕获 / 剪影）</b>：不再是独立管线，而是用 {@link PipelineModifier}
 *       把原版 <b>outline 管线</b>（{@code RenderPipelines.OUTLINE_CULL / OUTLINE_NO_CULL}）
 *       临时改造成「我们的着色器 + 深度写入」的版本。原因见
 *       {@code SupernovaWarhammerOutlineRenderer#captureTarget}：
 *       26.1.2 里 <b>拿不到任意 RenderType 背后的贴图 Identifier</b>
 *       （{@code RenderType.state} 是 private、没有 getter，{@code RenderSetup.getTextures()}
 *       只给 GpuTextureView），所以「按贴图 alpha 抠形」这件事只能借原版 outline 渲染类型
 *       自带的 Sampler0（它天生就是几何自己的贴图）+ 我们自己的片元着色器来完成。
 *       这也正是原版发光轮廓捕获的做法。</li>
 *   <li><b>supernova_edge（边圈）</b>：一条全新的自定义管线 {@link #EDGE_PIPELINE}，
 *       全屏三角形（{@code VertexFormat.EMPTY} + TRIANGLES，和原版 {@code screenquad} 一致），
 *       片元按屏幕 UV 采样剪影 + 剪影深度，落在剪影内部的像素丢弃、被更近几何挡住的像素丢弃，
 *       详见其 fsh 注释与 {@code SupernovaWarhammerOutlineRenderer#drawEdgePass}。</li>
 * </ul>
 * 都挂在 {@code full_funny:} 命名空间 ⇒ Iris / Oculus 不会给它们套光影包的 program，
 * 自定义着色器原样运行 ⇒ 光影包下轮廓保持纯标记色。
 *
 * <p>★ <b>「光影下派生管线被 Iris 拦掉」是错的</b>（2026-11-30 对照 Iris 1.11.2 源码 +
 * 实机验证推翻）：{@code MixinShaderManager_Overrides} 在 {@code GlDevice#getOrCompilePipeline}
 * 的 {@code HEAD} 只做「查得到 program 就替换」，查不到时<b>只写一条日志然后放行</b>；
 * 而它按 {@code RenderPipeline} 对象身份查表，改造器造出来的派生管线必然查不到。
 * 所以日志里
 * {@code Missing program minecraft:pipeline/outline_no_cull/transform/full_funny/supernova_capture}
 * 是噪音，剪影与边圈在光影下照常工作。详见
 * {@code SupernovaWarhammerOutlineRenderer} 类注释「Iris 下的真实行为」。
 *
 * 资源：{@code assets/full_funny/shaders/core/supernova_*.{vsh,fsh}}（26.1.2 没有对应的 json）。
 */
@OnlyIn(Dist.CLIENT)
// ★ 26.1.2 的 @EventBusSubscriber 没有 bus 属性了：NeoForge 按事件类型自动分流
// （实现 IModBusEvent 的走 MOD 总线，其余走 GAME 总线）。RegisterRenderPipelinesEvent /
// RegisterPipelineModifiersEvent 都是 IModBusEvent ⇒ 这个类照旧会被 MOD 总线调用。
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaOutlineShaderRegistration {

	/** 捕获着色器（顶点 + 片元同名）：剪影 = 纯标记色 + 贴图 alpha 定形。 */
	public static final Identifier CAPTURE_SHADER =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "core/supernova_outline");

	/** 边圈着色器（顶点 + 片元同名）：全屏三角形 + 屏幕空间剪影比对。 */
	public static final Identifier EDGE_SHADER =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "core/supernova_edge");

	/**
	 * 边圈管线：全屏三角形（无顶点缓冲，靠 {@code gl_VertexID} 造顶点），
	 * 采样 Sampler0 = 剪影颜色、Sampler1 = 剪影深度；不写深度、半透明混合。
	 *
	 * <p>深度测试 {@code LEQUAL} 是<b>必须</b>的：片元着色器把 {@code gl_FragDepth} 写成
	 * 「该像素对应的实体深度」（从剪影深度里取），于是硬件深度测试自动完成
	 * 「墙 / 更近的生物挡住描边」这件旧版靠 8 个偏移副本各自做深度测试完成的事。
	 */
	public static final RenderPipeline EDGE_PIPELINE = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "pipeline/supernova_edge"))
			.withVertexShader(EDGE_SHADER)
			.withFragmentShader(EDGE_SHADER)
			.withSampler("Sampler0")
			.withSampler("Sampler1")
			// 描边像素宽度 / 不透明度：std140 UBO，名字必须和 fsh 里的 uniform 块一致。
			.withUniform("SupernovaParams", UniformType.UNIFORM_BUFFER)
			.withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.withCull(false)
			.withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
			.build();

	/**
	 * 捕获管线改造器：把原版 outline 管线换成我们的着色器，并<b>打开深度测试 + 深度写入</b>。
	 *
	 * <p>原版 outline 管线没有深度状态（{@code OUTLINE_SNIPPET} 里
	 * {@code depthStencilState} 是 {@code Optional.empty()}）—— 原版发光只要颜色，不要深度。
	 * 我们的剪影目标<b>额外需要每个像素的实体深度</b>：边圈要把 {@code gl_FragDepth} 写成
	 * 实体深度才能让墙 / 生物挡住描边（见 {@link #EDGE_PIPELINE}）。捕获时深度缓冲清成
	 * 1.0、实体片元都通过 {@code LEQUAL} 并写深度 ⇒ 剪影深度 = 该像素最近标记实体的深度。
	 */
	public static final ResourceKey<PipelineModifier> CAPTURE_MODIFIER = ResourceKey.create(
			PipelineModifier.MODIFIERS_KEY,
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_capture"));

	/** 边圈管线是否已经注册（渲染器据此决定画不画）。 */
	private static volatile boolean edgePipelineRegistered;
	/** 捕获改造器是否已经注册（两个都就绪才画）。 */
	private static volatile boolean captureModifierRegistered;

	private SupernovaOutlineShaderRegistration() {
	}

	@SubscribeEvent
	public static void onRegisterPipelines(RegisterRenderPipelinesEvent event) {
		event.registerPipeline(EDGE_PIPELINE);
		edgePipelineRegistered = true;
		FullFunnyMod.LOGGER.info("[snw-outline] render pipeline registered on MOD bus: {}",
				EDGE_PIPELINE.getLocation());
	}

	@SubscribeEvent
	public static void onRegisterPipelineModifiers(RegisterPipelineModifiersEvent event) {
		event.register(CAPTURE_MODIFIER, SupernovaOutlineShaderRegistration::modifyCapturePipeline);
		captureModifierRegistered = true;
		FullFunnyMod.LOGGER.info("[snw-outline] pipeline modifier registered on MOD bus: {}",
				CAPTURE_MODIFIER.identifier());
	}

	/**
	 * 只改造原版两条 outline 管线（捕获批里只会出现这两条）；其余管线原样返回。
	 *
	 * <p>★ {@link RenderPipeline#toBuilder()} 会把 samplers / uniforms / 顶点格式 /
	 * 顶点模式都继承过来（{@code OUTLINE_SNIPPET} = {@code POSITION_TEX_COLOR} + QUADS +
	 * Sampler0 + DynamicTransforms + Projection），所以我们<b>只换 shader、只加深度状态</b>，
	 * 几何接口和原版 outline 完全一致 —— 这正是「剪影 = 原版发光捕获」的来源。
	 *
	 * <p>★ 返回的新管线必须用一个<b>唯一</b> location（NeoForge 传进来的 {@code name}），
	 * 否则 {@code PipelineModifierStack} 会抛 IllegalStateException（防止缓存互相污染）。
	 */
	private static RenderPipeline modifyCapturePipeline(RenderPipeline pipeline, Identifier name) {
		if (pipeline != RenderPipelines.OUTLINE_CULL && pipeline != RenderPipelines.OUTLINE_NO_CULL) {
			return pipeline;
		}
		return pipeline.toBuilder()
				.withLocation(name)
				.withVertexShader(CAPTURE_SHADER)
				.withFragmentShader(CAPTURE_SHADER)
				.withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true))
				.build();
	}

	/** 边圈管线；管线是静态注册的，任何时候都能拿到（着色器编译失败时由 ShaderManager 直接崩，不会静默为 null）。 */
	public static RenderPipeline edgePipeline() {
		return EDGE_PIPELINE;
	}

	/** 两个自定义着色器（边圈管线 + 捕获改造器）是否都就绪；未就绪时渲染器整体跳过轮廓并只警告一次。 */
	public static boolean ready() {
		return edgePipelineRegistered && captureModifierRegistered;
	}
}
