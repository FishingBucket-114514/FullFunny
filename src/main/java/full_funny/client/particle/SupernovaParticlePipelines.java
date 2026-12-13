package full_funny.client.particle;

import java.util.Optional;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.CompareOp;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;

/**
 * 超新星击杀光团的粒子渲染<b>管线</b>（26.1.2）。
 *
 * <p><b>为什么需要这个类</b>：1.21.1 里光团粒子自己实现了一个
 * {@code ParticleRenderType}，在 {@code begin()} 里直接改 GL 状态
 * （{@code enableDepthTest} / {@code disableDepthTest}、{@code depthMask(false)}、
 * {@code disableCull}、blend、粒子着色器 + 粒子图集）。26.1.2 把这一套换成了
 * {@code RenderPipeline}（深度/混合/剔除/顶点格式/采样器全部烘焙在管线里，
 * {@code RenderSystem} 的立即模式状态机已经不存在），所以这里把原来的 GL 状态
 * 逐条翻译成两条管线，再由 {@link SupernovaKillParticle#getLayer()} 按视角挑选：
 *
 * <ul>
 *   <li>{@link #GLOW_WITH_DEPTH_TEST}：第一人称 —— 手持物品 / 手臂已经写进深度，
 *       开深度测试粒子才会被手正确遮住，不会再盖到手持物品上；
 *       同时 {@code writeDepth = false}（原来就是 {@code depthMask(false)}）。</li>
 *   <li>{@link #GLOW_NO_DEPTH_TEST}：其它视角 —— 完全不做深度测试（原实现的语义），
 *       遮挡由粒子自身的 {@code level.clip(...)} 射线检测负责。</li>
 * </ul>
 *
 * <p>两条管线都基于原版 {@code RenderPipelines.PARTICLE_SNIPPET}
 * （{@code core/particle} 着色器、{@code DefaultVertexFormat.PARTICLE}、
 * {@code Sampler0} 图集 + {@code Sampler2} 光照图），再叠加原来那几项状态：
 * 半透明混合、关背面剔除。（{@code RenderSystem.disableCull()} 等价于
 * {@code withCull(false)}；{@code defaultBlendFunc()} 等价于
 * {@code BlendFunction.TRANSLUCENT}。）
 *
 * <p>管线必须在 <b>MOD 总线</b>的 {@link RegisterRenderPipelinesEvent} 里注册
 * （原版会在加载着色器时预编译 {@code RenderPipelines.getStaticPipelines()} 里的全部管线，
 * 没注册的管线不会被预编译）。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = "full_funny", value = Dist.CLIENT)
public final class SupernovaParticlePipelines {

	/** 第一人称：开深度测试（被手 / 地形正确遮挡），不写深度，关剔除。 */
	public static final RenderPipeline GLOW_WITH_DEPTH_TEST = RenderPipeline.builder(RenderPipelines.PARTICLE_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("full_funny", "pipeline/supernova_glow"))
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.withCull(false)
			.withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false))
			.build();

	/** 其它视角：不做深度测试，也不写深度，关剔除。 */
	public static final RenderPipeline GLOW_NO_DEPTH_TEST = RenderPipeline.builder(RenderPipelines.PARTICLE_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath("full_funny", "pipeline/supernova_glow_no_depth"))
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.withCull(false)
			.withDepthStencilState(Optional.<DepthStencilState>empty())
			.build();

	/**
	 * 环绕飞盘残影用的管线：在原版自发光半透明实体管线基础上打开深度写入。
	 * <p>残影用原版不写深度的管线时，随后绘制的半透明流体会整层盖住它；
	 * 改成写深度后，位于水面之前的残影会把水挡掉，水面之后的仍被正确遮住。
	 */
	public static final RenderPipeline GHOST_TRAIL_FLUID = RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE.toBuilder()
			.withLocation(Identifier.fromNamespaceAndPath("full_funny", "pipeline/ghost_trail_fluid"))
			.withDepthStencilState(new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true))
			.build();

	/** 第一人称用的粒子层（半透明通道、粒子图集、上面的开深度测试管线）。 */
	public static final SingleQuadParticle.Layer GLOW_WITH_DEPTH_TEST_LAYER = new SingleQuadParticle.Layer(true,
			TextureAtlas.LOCATION_PARTICLES, GLOW_WITH_DEPTH_TEST);

	/** 其它视角用的粒子层（半透明通道、粒子图集、上面的无深度测试管线）。 */
	public static final SingleQuadParticle.Layer GLOW_NO_DEPTH_TEST_LAYER = new SingleQuadParticle.Layer(true,
			TextureAtlas.LOCATION_PARTICLES, GLOW_NO_DEPTH_TEST);

	/**
	 * 开光影时用的粒子层：<b>直接用原版不透明粒子层</b>。
	 *
	 * <p>★ 不能用自定义 {@code RenderPipeline}：运行实例日志已经证实，击杀瞬间 Iris 会报
	 * {@code Missing program full_funny:pipeline/supernova_glow_opaque in override list}，
	 * 自定义管线不在光影包的程序映射里，粒子会被画成暗色方块。原版
	 * {@link RenderPipelines#OPAQUE_PARTICLE} 有完整的 Iris/ShaderMod 映射，
	 * 配合硬边 alpha 的 {@code supernova_circle_cutout} 贴图即可正常渲染。
	 */
	public static final SingleQuadParticle.Layer GLOW_ONLY_LAYER = SingleQuadParticle.Layer.OPAQUE;

	private SupernovaParticlePipelines() {
	}

	@SubscribeEvent
	public static void onRegisterRenderPipelines(RegisterRenderPipelinesEvent event) {
		event.registerPipeline(GLOW_WITH_DEPTH_TEST);
		event.registerPipeline(GLOW_NO_DEPTH_TEST);
		// 残影改用写深度的派生管线，流体处也能看见。
		event.registerPipeline(GHOST_TRAIL_FLUID);
	}

	/**
	 * 光影（Iris / Oculus 一类）现在是否接管了渲染。
	 *
	 * <p>用反射探路，不硬依赖 Iris：拿不到这个类 / 方法就当「没开光影」，走原来的半透明层。
	 * {@code IrisApi.getInstance().isShaderPackInUse()} 在光影包里、以及光影仍在编译时都算 true。
	 */
	public static boolean shadersInUse() {
		try {
			Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
			Object instance = api.getMethod("getInstance").invoke(null);
			Object inUse = api.getMethod("isShaderPackInUse").invoke(instance);
			return inUse instanceof Boolean flag && flag;
		} catch (Throwable ignored) {
			return false;
		}
	}
}
