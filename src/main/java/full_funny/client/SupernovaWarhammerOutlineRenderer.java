package full_funny.client;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.Set;

import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import it.unimi.dsi.fastutil.objects.Object2ObjectSortedMaps;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.BlockFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelPartFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;

import it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap;

/**
 * <b>超新星巨锤：给「我标了组的生物」画发光轮廓</b>（客户端渲染）。
 *
 * <h2>为什么不是原版 {@code GLOWING}</h2>
 * 原版发光效果把轮廓叠回来时不做深度测试，<b>会穿墙</b>。玩家明确要求轮廓
 * <b>可以被方块 / 生物 / 手持物品遮挡</b>，原版那套做不到，只能自己画。
 *
 * <h2>整体架构（和原版发光同思路：离屏剪影 + 像素空间出边圈）</h2>
 * 每帧两步，<b>分在两个阶段</b>（时机是这套实现的命门，见下面「怎么做到能遮挡」）：
 * <ol>
 *   <li><b>捕获</b>（{@link RenderLevelStageEvent.AfterOpaqueBlocks}：地形已画完、
 *       生物还没画）：把每只标记生物画进<b>离屏剪影纹理</b>（颜色 = 纯标记色，
 *       alpha 由<b>几何自己的贴图</b>定形，深度 = 实体真实深度）。
 *       实现方式：把实体的 submit 节点收进一个私有集合，把每个 submit 的
 *       {@code outlineColor} 强制成标记色，然后交给原版 {@code ModelFeatureRenderer} /
 *       {@code ItemFeatureRenderer} / {@code BlockFeatureRenderer} —— 它们会把几何
 *       <b>再画一遍</b>进 {@link OutlineBufferSource}（正是原版发光捕获用的那条路径），
 *       落批时把着色器换成 {@code full_funny:core/supernova_outline}、输出目标换成我们的
 *       离屏目标（{@link RenderSystem#outputColorTextureOverride}）。</li>
 *   <li><b>边圈</b>（{@link RenderLevelStageEvent.AfterTranslucentFeatures}：地形 + 实体
 *       + 实体半透明外层全都画完了）：一次全屏三角形（{@code full_funny:core/supernova_edge}）：
 *       像素在剪影内部 → 丢弃（这是「内部丢弃」，与实体本体这帧怎么画完全解耦，
 *       <b>「轮廓色大片盖住生物」这类 bug 从结构上消灭</b>）；像素在剪影外但八个方向
 *       之一「往回看」落在剪影里 → 取那个源像素的标记色画成边圈；
 *       {@code gl_FragDepth} 写成源像素的实体深度，硬件 {@code LEQUAL} 深度测试
 *       负责「墙 / 更近的生物 / 之后画的手持物挡住描边」。</li>
 * </ol>
 *
 * <h2>★ 26.1.2 逼出来的算法差异（1.21.1 版是「画 8 个偏移几何副本」）</h2>
 * 1.21.1 的做法是「把生物几何向屏幕八个方向各偏移若干像素画 8 个副本，每个副本绑上
 * 几何自己的贴图按 alpha 定形，片元按屏幕 UV 采样剪影丢掉内部」。26.1.2 做不到「给几何
 * 换一条自定义管线但继续用它自己的贴图」——
 * {@code RenderType.state}（{@code RenderSetup}）是 private 且<b>没有 getter</b>，
 * {@code RenderSetup.getTextures()} 只给 {@code GpuTextureView} 不给 Identifier，
 * 所以<b>拿不到任意渲染类型背后的贴图 Identifier</b>，也就没法为它建配套的自定义
 * RenderType（自定义管线必须自己声明 {@code Sampler0} 用哪张贴图）。
 * 因此改成语义等价、但只用「剪影纹理」的屏幕空间算法：
 * <ul>
 *   <li><b>形状</b>：剪影本身就是「按贴图 alpha 抠过形」的可见像素集合，所以
 *       「八个方向偏移后的几何 ∪」≡「剪影在八个方向上的膨胀」，两者覆盖的像素集合
 *       完全相同（这一点是纯集合论，不依赖几何）。旧实现里每个副本只剩「自己多出来的
 *       那一个月牙」，八个拼成一圈；新实现直接在片元里做「八方向往回流」。</li>
 *   <li><b>深度</b>：旧实现里偏移副本在像素 p 的片元深度 = 源像素 p−Δ 处几何的深度；
 *       新实现从<b>捕获时就写了深度的剪影目标</b>里取 p−Δ 的深度写进 {@code gl_FragDepth}
 *       —— 数值完全一样，连「8 个副本深度相同、不互相遮挡」这个性质也一致。</li>
 *   <li><b>代价</b>：旧实现每帧 1 次捕获 + 8 次几何重画；新实现 1 次捕获 + 1 个全屏
 *       三角形（绝大多数像素只做 1 次纹理采样就 discard）。</li>
 *   <li><b>风险 / 差异</b>：①描边是「一遍」画出来的，不再有 8 个副本互相叠加，
 *       重叠月牙处的 alpha 从「叠加接近不透明」变成单次 {@code OUTLINE_ALPHA}（240/255），
 *       肉眼几乎无差；②同一像素被两只标记生物同时膨胀到时，新实现取<b>深度更近</b>的
 *       那个的标记色（旧实现是两个副本各自叠加混合）；③自定义几何
 *       （{@code submitCustomGeometry}）没有 outline 版本、进不了剪影 —— 旧实现能捕获它。
 *       模组实体若用自定义几何描边会缺一块（原版实体 / 盔甲 / 手持物 / 方块展示物都不受影响）。</li>
 * </ul>
 *
 * <h2>描哪些图层（★ 这一节是「外轮廓」的定义，改之前先读）</h2>
 * 捕获走的是原版发光的 outline 通道，所以「描哪些层」由渲染类型自己的
 * {@code OutlineProperty} 决定，规则和 1.21.1 版完全一致：
 * <ul>
 *   <li><b>本体 + 盔甲</b>：按各自贴图的 alpha 抠形。盔甲贴图的透明像素<b>绝不填实</b>
 *       —— 旧版曾把盔甲几何整块填进剪影（想消掉透明口袋造成的「洞」），结果剪影
 *       边界变成了<b>四边形的边界</b>，描边整整一圈落在装备叠加层贴图的透明区上
 *       （玩家反馈的「描边画在装备透明纹理部分」就是这么来的）。宁可接受贴图里
 *       真正看穿的透明小洞，也不能沿四边形描边。</li>
 *   <li><b>手持 / 穿戴物品</b>：<b>参与</b>，和原版 {@code GLOWING} 的轮廓一致 ——
 *       {@code ItemFeatureRenderer} 在 {@code outlineColor != 0} 时会把每根
 *       {@code BakedQuad} 再灌一遍，用的还是<b>几何自己的渲染类型</b>（方块图集），
 *       所以描边贴着 sprite 的可见像素走。（★ 旧版把物品整层排除，原因是「边圈副本当时
 *       没绑几何自己的贴图」导致沿四边形描一圈；那个坑现在从结构上不存在了。）</li>
 *   <li><b>附魔闪光</b>（{@code glint / entityGlint / armorEntityGlint}）：整层不参与
 *       —— {@code RenderTypes.GLINT} 没有 {@code OutlineProperty.AFFECTS_OUTLINE}，
 *       原版 outline 通道根本不会接它。旧版手写的 {@code shouldSkipLayer} 判定
 *       （「贴图路径里带 glint 的层不描」）在 26.1.2 由数据表达，效果相同。</li>
 * </ul>
 *
 * <h2>怎么做到「能遮挡」（★ 边圈的绘制时机，改之前先读）</h2>
 * 边圈挂在 {@link RenderLevelStageEvent.AfterTranslucentFeatures} —— 地形、实体本体、
 * 实体半透明外层、实体其它半透明特征都已经画完，<b>主深度缓冲里既有方块也有生物</b>：
 * <ul>
 *   <li>边圈片元的 {@code gl_FragDepth} = 实体深度，深度测试（{@code LEQUAL}）开着
 *       ⇒ 墙 / 更近的方块后面的边圈过不了深度测试，被挡住；</li>
 *   <li><b>更近的生物</b>（连半透明外壳也算：{@code ENTITY_TRANSLUCENT} 是
 *       {@code LESS_THAN_OR_EQUAL + 写深度}）深度更近 ⇒ 同样挡掉边圈；</li>
 *   <li><b>更远的生物</b>先画、深度更远 ⇒ 边圈以更近的实体深度通过测试，
 *       画在它们<b>上面</b>（这才是「描边不被后面的生物啃掉」的关键）；</li>
 *   <li>手持物品、GUI 在 {@code AfterLevel} 之后画 ⇒ 照常盖住边圈；</li>
 *   <li>半透明流体（水）更晚画，会把边圈调淡一层 —— ★ 玩家拍板：接受。</li>
 * </ul>
 *
 * <p>★★ <b>为什么绝不能画在 {@link RenderLevelStageEvent.AfterOpaqueBlocks}</b>
 * （2026-11-20 之前就是这么干的，玩家两次反馈的根因都在这里）：那一刻生物<b>一只都还没画</b>，
 * 主深度里只有方块。边圈自己<b>不写深度</b>（不污染场景深度），所以之后画的
 * <b>每一只</b>生物——不管在目标生物前面、后面还是半透明——都能通过深度测试并直接盖掉边圈：
 * <ul>
 *   <li><b>「描边被后面的生物遮挡」</b>：目标生物的剪影外那一圈像素上没有任何深度数据，
 *       后面那只伸出来的生物以「比远平面近」通过测试，把边圈啃掉一块；</li>
 *   <li><b>「史莱姆等外层纹理生物描边显示不全」</b>：外层是 {@code entityTranslucent}
 *       （半透明），在边圈之后画、以外壳颜色混上去，把整整一圈边圈洗成一条淡淡的灰线
 *       （外壳 alpha≈0.7 ⇒ 只有三成描边色漏出来），看上去就是「描边只剩几段」。
 *       ★ 注意形状是对的（剪影本来就含外层，因为 {@code entityTranslucent} 默认
 *       {@code AFFECTS_OUTLINE}），缺的只是「画在谁上面」。</li>
 * </ul>
 *
 * <h2>颜色 / 谁能看见 / 光影</h2>
 * 颜色取「我给它标组时用的那个分组」（{@link SupernovaWarhammerClientGlow#markColor}），
 * 逐玩家的标记集合，非组所属者根本收不到数据。
 * 两个着色器都挂在 {@code full_funny:} 命名空间（{@link SupernovaOutlineShaderRegistration}），
 * Iris / Oculus 只接管 {@code minecraft:} 命名空间的原版程序 —— 自定义程序原样运行，
 * 所以<b>光影包下轮廓也是纯标记色、全亮度，和无光影时一模一样，不会变色</b>。
 *
 * <h2>★ Iris 下的真实行为（2026-11-30 实测推翻旧结论，改之前先读）</h2>
 * 旧结论说「光影下用 PipelineModifier 造出来的派生管线会被 Iris 拦下、剪影出不来」，
 * 于是光影下直接 {@code return}（等于没有描边）+ 退回原版发光。<b>这是错的</b>，
 * 证据在 Iris 1.11.2 自己的代码里：
 * <ul>
 *   <li>{@code MixinShaderManager_Overrides#redirectIrisProgram} 注入在
 *       {@code GlDevice#getOrCompilePipeline} 的 {@code HEAD}，只在
 *       <b>查到了对应 program</b> 时 {@code cir.setReturnValue(iris 的 GlRenderPipeline)}；
 *       查不到时它<b>只写一条日志</b>（{@code minecraft:} 命名空间打 FATAL，其它打 ERROR），
 *       然后<b>原样放行</b>，让原版用管线自己声明的着色器去编译。</li>
 *   <li>{@code IrisPipelines#getPipeline} 用 {@code RenderPipeline} <b>对象身份</b>查表，
 *       {@code getOrDefault(shader, FAKE_FUNCTION)} 而 {@code FAKE_FUNCTION = p -> null} ——
 *       派生管线永远查不到 ⇒ 永远走上面那条"只记日志"的分支。</li>
 * </ul>
 * 所以日志里那条
 * {@code Missing program minecraft:pipeline/outline_no_cull/transform/full_funny/supernova_capture}
 * 是<b>纯噪音</b>，剪影照常画进离屏目标、边圈照常画出来。实测（ComplementaryUnbound +
 * Iris 1.11.2 + 26.1.2）：捕获 {@code ok}、边圈 {@code drawn}、画面里描边正常。
 * ★ 顺带更正另一条旧结论：{@code setGlowingTag} 那套光影回退<b>本来就无效</b>（已删）。
 *
 * <p>★ 两种情况下边圈还要<b>再往后推，推到 {@link RenderLevelStageEvent.AfterLevel}</b>
 * （见 {@link #deferEdgePass()}）：
 * <ol>
 *   <li><b>光影包</b>：Iris 的合成阶段（{@code iris$endLevelRender} → {@code finalizeLevelRendering}）
 *       注入在 {@code LevelRenderer#renderLevel} 里 {@code FrameGraphBuilder#execute} 之后、
 *       {@code modelViewStack.popMatrix()} 处，会把整幅成品合成回主画面 ——
 *       {@code renderLevel} 里画进去的任何东西都会被它整幅覆盖；</li>
 *   <li><b>改进透明</b>（{@code GraphicsStatus.FABULOUS} / {@code Minecraft#useShaderTransparency}）：
 *       半透明实体被画进独立目标，在 main pass<b>之后</b>才合成回主画面 —— 在主 pass 里
 *       画的边圈会被那层合成物盖住（就是本轮修的「史莱姆把描边洗淡」）。</li>
 * </ol>
 * {@code AfterLevel}（在 {@code GameRenderer#renderLevel} 里、{@code levelRenderer.renderLevel}
 * 返回之后 post）恰好在这两者之后、在 {@code GameRenderer} 清深度并画第一人称手之前，
 * 主深度里仍是本帧场景深度，{@code LEQUAL} 照样能挡。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class SupernovaWarhammerOutlineRenderer {

	/**
	 * 描边宽度<b>默认值</b>（像素）—— 真正的宽度来自配置项
	 * {@code supernova_warhammer.outline_thickness}（{@link FullFunnyConfig#outlineThicknessPixels()}），
	 * 配置界面拉动滑块立刻生效。此常量只在配置没加载好时兜底。
	 */
	private static final double DEFAULT_OUTLINE_PIXELS = 3.0D;

	/**
	 * 描边宽度的<b>上限</b>（像素）。
	 *
	 * <p>玩家要求「描边贴合模型」：这条管线是<b>屏幕空间膨胀</b>，宽度一旦偏大就不再是
	 * 「沿轮廓的一圈线」，而是以剪影为中心向四周外扩的光晕（穿装备的怪剪影宽，最明显）。
	 * 所以把实际生效值压在这个上限内 —— 配置滑条仍可调，但不会再退化成光晕。
	 *
	 * <p>真正的「沿顶点法线外扩」需要重写 {@code supernova_edge.fsh} 与捕获管线，
	 * 属于另一件事；这里先把观感收敛到贴合。
	 */
	private static final double HUG_MAX_PIXELS = 3.4D;

	/** 飞盘外轮廓宽度的兜底值（像素）：配置项 {@code throwing_disc.outline_thickness} 的默认值。 */
	private static final double DEFAULT_DISC_OUTLINE_PIXELS = 3.5D;

	/**
	 * 飞盘外轮廓的<b>辉光</b>：{宽度倍数, 浓度}，由外到内各画一圈，最后再盖一层实边。
	 *
	 * <p>玩家要求「开光影的时候飞盘外轮廓要发光」：边圈是纯色后处理，光影不会给它做泛光，
	 * 所以在实边外面再垫两圈更宽、更淡的同色边 —— 视觉上就是「实线 + 往外散开的辉光」。
	 */
	private static final double[][] DISC_GLOW_RINGS = { };

	/** 轮廓的不透明度：255 = 实色。放在靠外的圈上，稍微留一点透明度更像「光」。 */
	private static final int OUTLINE_ALPHA = 0xF0;

	/**
	 * 八个偏移方向：右 / 左 / 上 / 下 + 四个对角线。
	 * 26.1.2 里这张表只用于 {@code supernova_edge.fsh} 的屏幕空间回流；
	 * Java 侧不再逐个方向画副本（见类注释「算法差异」）。
	 */
	private static final int[][] OFFSETS = {
			{ 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 },
			{ 1, 1 }, { 1, -1 }, { -1, 1 }, { -1, -1 }
	};

	/** 对角线方向的归一化系数：让斜向副本和正交副本偏移同样多的「像素」。 */
	private static final double DIAGONAL_SCALE = 1.0D / Math.sqrt(2.0D);

	/** 边圈参数 UBO 的大小（std140：一个 vec4 对齐到 16 字节）。 */
	private static final int EDGE_PARAM_UBO_SIZE = 16;

	// ------------------------------------------------------------------
	// 离屏剪影目标
	// ------------------------------------------------------------------

	/**
	 * 本帧的「标记实体剪影」：颜色 = 最近标记实体的标记色（画过 = alpha 1，没画 = alpha 0），
	 * 深度 = 该像素最近标记实体的真实深度。
	 *
	 * <p>★ 26.1.2 的剪影目标<b>必须带深度附件</b>（1.21.1 版是纯颜色目标）：边圈要把
	 * {@code gl_FragDepth} 写成「源像素处的实体深度」，否则只能拿主深度缓冲凑，
	 * 而主深度在实体被墙挡住的地方存的是墙的深度 —— 那会把描边画到墙上去。
	 */
	/**
	 * <b>一套描边</b>：自己的离屏剪影目标 + 本帧待画的实体 + 自己的像素宽度。
	 *
	 * <p>为什么分两套：标组生物（超新星巨锤）和飞盘 / 被点名生物<b>各有一个粗细配置</b>，
	 * 而边圈是「全屏后处理 + 一个统一的像素宽度 uniform」—— 同一个剪影里没法给不同实体用
	 * 不同宽度。所以拆成两个剪影目标，各自捕获、各自画一遍。
	 */
	private static final class Layer {
		private final String name;
		/** 全屏后处理的名字（排查渲染问题时能在 GPU 抓帧里认出来）。 */
		private final String passName;
		@Nullable
		private TextureTarget target;
		/** 本帧待画的实体 / 捕获有没有出东西。 */
		@Nullable
		private List<Target> pending;
		private boolean visible;

		private Layer(String key, String passName) {
			this.name = key;
			this.passName = passName;
		}

		/** 每帧开头清掉上一帧的残留（正常情况下绘制阶段就取走了，这里只是兜底）。 */
		private void reset() {
			this.pending = null;
			this.visible = false;
		}
	}

	/** 标组生物（超新星巨锤）：颜色 = 分组色，粗细 = {@code supernova_warhammer.outline_thickness}。 */
	private static final Layer MARK_LAYER = new Layer("supernova silhouette", "full_funny supernova edge pass");
	/** 环绕中的飞盘 / 被右键点名的生物：颜色固定 D97AFE，粗细 = {@code throwing_disc.outline_thickness}。 */
	private static final Layer DISC_LAYER = new Layer("disc silhouette", "full_funny disc edge pass");
	/**
	 * 环绕飞盘 / 三叉戟<b>本体</b>：颜色固定 D97AFE，粗细同飞盘配置。
	 *
	 * <p>为什么本体要单独一层：{@link #captureLayer} 是把一批实体画进同一张剪影，
	 * 再对整张做膨胀取边。本体和它锁定的怪混在一起时，两个模型之间的空白也会被
	 * 膨胀出一圈边（玩家反馈过「描边浮在空气里」）。拆成单独一层后，本体那圈边
	 * 只贴着本体自己的模型走，目标那圈边也只贴着目标走。
	 */
	private static final Layer ORBIT_LAYER = new Layer("orbit body silhouette", "full_funny orbit body edge pass");
	/**
	 * 寻猎锁定的目标（指示器亮起的那只生物）：颜色白色，宽度固定 {@value #HUNT_OUTLINE_PIXELS} 像素。
	 *
	 * <p>从飞盘层里拆出来，是为了让「寻猎描边 2 像素」不连带改掉飞盘本体的粗细 ——
	 * 两者以前共用 {@code throwing_disc.outline_thickness}，调一个就两个一起变。
	 */
	private static final Layer HUNT_LAYER = new Layer("hunting target silhouette", "full_funny hunting edge pass");

	/** 寻猎目标描边的固定宽度（像素）：玩家要求 2 像素。 */
	private static final double HUNT_OUTLINE_PIXELS = 2.0D;

	private static boolean ensureTarget(Layer layer, Minecraft mc) {
		RenderTarget main = mc.getMainRenderTarget();
		// 窗口最小化时尺寸会是 0，TextureTarget 建 0 尺寸会抛 IllegalArgumentException，直接跳过本帧。
		if (main.width <= 0 || main.height <= 0) {
			return false;
		}
		if (layer.target == null) {
			layer.target = new TextureTarget("full_funny " + layer.name, main.width, main.height, true);
		} else if (layer.target.width != main.width || layer.target.height != main.height) {
			layer.target.resize(main.width, main.height);
		}
		return true;
	}

	/**
	 * 把剪影目标清成全透明 + 深度 1.0。
	 *
	 * <p>1.21.1 版靠 {@code setClearColor} 一次性设定；26.1.2 的 {@code RenderTarget}
	 * 没有清屏色概念，清屏统一走 {@code CommandEncoder}（必须在任何 render pass 之外调）。
	 * 颜色清成 0/0/0/0：alpha 0 = 「这里没有标记生物」，深度 1.0 = 远平面。
	 */
	private static void clearTarget(Layer layer) {
		if (layer.target == null) {
			return;
		}
		GpuTexture color = layer.target.getColorTexture();
		GpuTexture depth = layer.target.getDepthTexture();
		if (color == null || depth == null) {
			return;
		}
		RenderSystem.getDevice().createCommandEncoder().clearColorAndDepthTextures(color, 0, depth, 1.0D);
	}

	// ------------------------------------------------------------------
	// 捕获用的「丢弃一切」缓冲源 + 原版特性渲染器
	// ------------------------------------------------------------------

	/**
	 * 一个「什么都不写」的空顶点消费者（丢弃一切顶点：非四边形几何、拿不到贴图的类型、
	 * 附魔闪光层……）。
	 *
	 * <p>★★ <b>每次调用都必须 new 一个新实例，绝不能缓存成单例。</b>这是
	 * 「生物拿着附魔物品时，旁边冒出好几个同色实体投影、还跟着动作乱晃」的根因：
	 * {@code ItemFeatureRenderer#getFoilBuffer} 会用 {@code VertexMultiConsumer} 把
	 * 「闪光层 + 本体层」两个消费者拼在一起逐顶点写，两个 delegate 是<b>同一个对象</b>时
	 * {@code VertexMultiConsumer.Double} 直接抛 {@code IllegalArgumentException("Duplicate delegates")}，
	 * 把实体渲染打断在「pushPose 了但没 popPose」的半截状态里。空消费者没有状态，新建代价可忽略。
	 */
	private static VertexConsumer discard() {
		return new DiscardingConsumer();
	}

	/** 见 {@link #discard()}。写法和原版 {@code OutlineBufferSource.EntityOutlineGenerator} 一致。 */
	private static final class DiscardingConsumer implements VertexConsumer {
		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			return this;
		}

		@Override
		public VertexConsumer setColor(int color) {
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setLineWidth(float width) {
			return this;
		}
	}

	/**
	 * 「正常一遍」的缓冲源：所有渲染类型都拿到 {@link #discard()} ——
	 * 捕获阶段我们只要 outline 的那一遍，实体本体不该以任何形式落到剪影目标里
	 * （否则剪影的 RGB 会被实体自身的明暗污染）。
	 */
	private static final class DiscardingBufferSource extends MultiBufferSource.BufferSource {
		private DiscardingBufferSource() {
			super(new ByteBufferBuilder(1536), Object2ObjectSortedMaps.emptyMap());
		}

		@Override
		public VertexConsumer getBuffer(RenderType renderType) {
			// ★ 每次新建（见 discard()：VertexMultiConsumer 不允许同一个 delegate 出现两次）。
			return discard();
		}
	}

	private static final DiscardingBufferSource DISCARD_SOURCE = new DiscardingBufferSource();
	private static final ModelFeatureRenderer MODEL_FEATURE_RENDERER = new ModelFeatureRenderer();
	private static final ModelPartFeatureRenderer MODEL_PART_FEATURE_RENDERER = new ModelPartFeatureRenderer();
	private static final ItemFeatureRenderer ITEM_FEATURE_RENDERER = new ItemFeatureRenderer();
	private static final BlockFeatureRenderer BLOCK_FEATURE_RENDERER = new BlockFeatureRenderer();

	/**
	 * outline 顶点收集器（原版发光捕获用的同一个类，颜色由 {@link OutlineBufferSource#setColor}
	 * 逐实体设定）。
	 *
	 * <p>★ 不是 final：万一某次落批在顶点中途炸了（模组渲染器抛异常会留下「写了一半」的
	 * 顶点缓冲，下一次 {@code build()} 会抛 "Not filled all elements of the vertex"），
	 * 直接换一个新的，别让它永久坏掉。
	 */
	private static OutlineBufferSource outlineSource = new OutlineBufferSource();

	/**
	 * 私有 submit 存储：既是 {@code SubmitNodeCollector}（{@code dispatcher.submit} 要的东西），
	 * 又是一个能把 {@code outlineColor} 改写成标记色的子类（见 {@link CapturingStorage}）。
	 * 每只生物用完立即 {@code clear()}，不跨生物 / 不跨帧留住 Model / RenderState。
	 */
	private static final CapturingStorage CAPTURE_STORAGE = new CapturingStorage();

	// ------------------------------------------------------------------
	// 哪些实体要画（捕获与边圈共用同一份判定结果）
	// ------------------------------------------------------------------

	/** 一只「这一帧要画轮廓」的生物 + 标记色 + 插值系数。 */
	private record Target(Entity entity, int argb, float partialTick) {
	}

	// ------------------------------------------------------------------
	// Iris（NeoForge 1.21.1 的事实标准）/ Oculus：阴影阶段检测
	// ------------------------------------------------------------------

	/** {@code IrisApiV0#getInstance()}，解析一次；{@code null} = 没找到 Iris。 */
	@Nullable
	private static Method IRIS_GET_INSTANCE;
	/**
	 * {@code IrisApi#isShaderPackInUse()}，解析一次；{@code null} = 没找到 Iris。
	 * <p>★ 光影包在用时必须<b>推迟边圈绘制</b>（见 {@link #pendingTargets}）：
	 * Iris 的合成阶段（{@code iris$endLevelRender}，注入在 {@code LevelRenderer#renderLevel}
	 * 的 {@code RETURN}）会把整幅成品拷回主画面 —— {@code renderLevel} 内部画进去的
	 * 任何东西都会被它整个覆盖。推迟到 {@link RenderLevelStageEvent.AfterLevel}
	 * （合成之后、清深度 / 画手持物之前）画，主深度缓冲里场景深度还在，
	 * {@code LEQUAL} 照样能挡。
	 */
	@Nullable
	private static Method IRIS_IS_SHADER_PACK_IN_USE;
	/**
	 * {@code IrisApiV0#isRenderingShadowPass()}，解析一次；{@code null} = 拿不到（老 API / 非 Iris）。
	 * <p>★ 必须跳过阴影渲染阶段：Iris 画阴影图时会把区块层事件<b>再触发一遍</b>（从太阳
	 * 视角）。监听器若照常工作：剪影目标会被绑进阴影图，投影矩阵会被 Iris 的阴影投影冲掉。
	 */
	@Nullable
	private static Method IRIS_IS_RENDERING_SHADOW_PASS;
	/** Iris API 是否已经探测过（避免每帧重复 forName）。 */
	private static boolean irisApiResolved;
	/** 着色器没注册上时只警告一次，别每帧刷日志。 */
	private static boolean warnedMissingShader;
	/** 光影推迟路径第一次启用时记一条日志（验证 Iris 检测真的生效），只记一次。 */
	private static boolean loggedDeferredPath;

	/**
	 * 捕获失败点（只 WARN 一次，避免每帧刷屏）。
	 *
	 * <p>为什么保留：捕获整条链路（{@code dispatcher.submit} → 原版特性渲染器 → outline
	 * 缓冲落批）任何一步抛异常都会被下面两处 {@code catch} 吞掉（单只生物画不出来不该让
	 * 整个世界渲染跟着崩）。吞异常时如果只写 debug 日志，玩家侧的表现就是"描边没了但日志干净"
	 * ——2026-11-30 那次"开光影无描边"排查就是被这一点拖了很久。所以这里升到 WARN 且只报一次。
	 */
	private static final Set<String> WARNED_FAILURES = new HashSet<>();

	private static void reportFailure(String point, Throwable error) {
		if (!WARNED_FAILURES.add(point)) {
			return;
		}
		FullFunnyMod.LOGGER.warn("[snw-outline] capture failure at {} (shaderPackActive={})",
				point, shaderPackActive(), error);
	}

	// ------------------------------------------------------------------
	// 视觉自检钩子（只在 -Dfull_funny.outlineSelftest=true 时生效，玩家侧永不开启）
	// ------------------------------------------------------------------

	/**
	 * 自检开关：{@code -Dfull_funny.outlineSelftest=true}（{@code gradlew runClient
	 * -PoutlineSelftest -PquickPlayWorld=<存档>}）时，把附近所有非玩家实体都当成描边目标。
	 *
	 * <p>为什么留这个钩子：描边是<b>纯画面效果</b>，"有没有画出来"没法靠日志断言。有了它，
	 * 起一次客户端就能在任意存档/任意光影包里稳定复现「视野内一堆带描边的实体」，
	 * 截图对比即可（2026-11-30 就是靠它证明了 Iris 下描边其实是正常的）。
	 * 只在显式打开时生效，正常游戏里这段代码永远不会跑。
	 */
	private static final boolean SELFTEST = Boolean.getBoolean("full_funny.outlineSelftest");

	private static void selftestMarkNearbyEntities(Minecraft mc, LocalPlayer player) {
		for (Entity entity : mc.level.entitiesForRendering()) {
			if (entity == player || entity.isRemoved() || entity.distanceToSqr(player) > 24.0D * 24.0D) {
				continue;
			}
			SupernovaWarhammerClientGlow.setExtraOutline(entity.getId(), 0xFFFF00FF);
		}
	}

	private static void resolveIrisApi() {
		if (irisApiResolved) {
			return;
		}
		irisApiResolved = true;
		for (String className : new String[] {
				// ★ Iris 1.8+（NeoForge 1.21.1 实测只有这个，解包确认：类叫 IrisApi，
				// 抽象类 + 静态 getInstance，isShaderPackInUse / isRenderingShadowPass
				// 都是实例方法）。
				"net.irisshaders.iris.api.v0.IrisApi",
				"net.irisshaders.iris.api.v0.IrisApiV0", // 旧 Iris
				"net.coderbot.iris.api.v0.IrisApiV0" // Oculus / 老 Iris
		}) {
			try {
				Class<?> api = Class.forName(className);
				IRIS_GET_INSTANCE = api.getMethod("getInstance");
				try {
					IRIS_IS_SHADER_PACK_IN_USE = api.getMethod("isShaderPackInUse");
				} catch (NoSuchMethodException veryOldIris) {
					IRIS_IS_SHADER_PACK_IN_USE = null;
				}
				try {
					IRIS_IS_RENDERING_SHADOW_PASS = api.getMethod("isRenderingShadowPass");
				} catch (NoSuchMethodException olderIris) {
					IRIS_IS_RENDERING_SHADOW_PASS = null;
				}
				FullFunnyMod.LOGGER.info("[snw-outline] Iris API resolved via {} (shadowPass={})",
						className, IRIS_IS_RENDERING_SHADOW_PASS != null);
				return;
			} catch (ReflectiveOperationException ignored) {
				// 这个包名不存在，试下一个。
			}
		}
	}

	/**
	 * <b>当前是否在 Iris 的阴影渲染阶段。</b>拿不到 API（老 Iris / Oculus / 无光影）时返回
	 * {@code false} 放行 —— 只有 Iris 会在阴影阶段走到这里。
	 */
	private static boolean inShadowPass() {
		resolveIrisApi();
		if (IRIS_IS_RENDERING_SHADOW_PASS == null || IRIS_GET_INSTANCE == null) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(IRIS_IS_RENDERING_SHADOW_PASS.invoke(IRIS_GET_INSTANCE.invoke(null)));
		} catch (RuntimeException | ReflectiveOperationException exception) {
			FullFunnyMod.LOGGER.debug("[snw-outline] Iris shadow-pass check failed", exception);
			return false;
		}
	}

	/**
	 * <b>当前是否有光影包在用</b>（Iris / Oculus）。拿不到 API 就当没有 ——
	 * 无光影环境的关卡内直画路径行为完全不变。
	 */
	public static boolean shaderPackActive() {
		resolveIrisApi();
		if (IRIS_IS_SHADER_PACK_IN_USE == null || IRIS_GET_INSTANCE == null) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(IRIS_IS_SHADER_PACK_IN_USE.invoke(IRIS_GET_INSTANCE.invoke(null)));
		} catch (RuntimeException | ReflectiveOperationException exception) {
			FullFunnyMod.LOGGER.debug("[snw-outline] Iris shader-pack check failed", exception);
			return false;
		}
	}

	// ------------------------------------------------------------------
	// 「本帧待画的边圈」：捕获与边圈分在两个阶段（时机见类注释「怎么做到能遮挡」）
	// ------------------------------------------------------------------

	/**
	 * 本帧「待画的边圈」：{@link RenderLevelStageEvent.AfterOpaqueBlocks} 里只做捕获
	 * （画进自己的离屏目标），边圈留到实体全部画完之后再画 ——
	 * 正常路径是 {@link RenderLevelStageEvent.AfterTranslucentFeatures}，
	 * 光影包 / 改进透明时再推到 {@link RenderLevelStageEvent.AfterLevel}（见 {@link #deferEdgePass()}）。
	 *
	 * <p>三份 {@code null} = 没有待画内容（本帧没有标记生物 / 已经画过）。
	 * 每帧捕获时整体覆盖、取走即清空，不会跨帧泄漏。
	 */

	private SupernovaWarhammerOutlineRenderer() {
	}

	// 26.1.2：RenderLevelStageEvent 变成抽象基类，每个阶段是一个子类；
	// NeoForge 的事件总线拒绝在抽象基类上注册监听器（"Cannot register listeners for abstract class"），
	// 所以这里必须把参数类型写成具体阶段子类，不能再靠 instanceof 过滤。
	@SubscribeEvent
	public static void onRenderLevel(RenderLevelStageEvent.AfterOpaqueBlocks event) {
		// ★ 这是本帧第一个关卡阶段：先清掉上一帧的待画内容。正常情况下边圈在
		// AfterTranslucentFeatures / AfterLevel 就已经取走并清空了，这里只是兜底
		// （例如上一帧渲染到一半切了维度 / 直接结束），保证绝不跨帧残留实体引用。
		MARK_LAYER.reset();
		DISC_LAYER.reset();
		ORBIT_LAYER.reset();
		HUNT_LAYER.reset();
		// ★ 光影包的阴影阶段会把区块层事件再触发一遍（从太阳视角）：剪影目标 / 深度
		// 都会被搅乱，直接跳过。
		if (inShadowPass()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		if (player == null || mc.level == null) {
			return;
		}
		// ★ 幽闭：黑雾把地形 / 实体压到眼前 2.5 格，但<b>外轮廓走的是不带雾的自定义
		//   剪影管线</b>（为了在光影包里也是纯色），雾管不到它 —— 于是远处被雾吞掉的生物
		//   反而只剩一圈发亮的轮廓「穿雾发光」（玩家要求：黑雾要盖住模组内所有外轮廓）。
		//   雾在的时候整帧既不捕获也不画边圈；雾一散（fadeFogStrength 归零）自动恢复，
		//   描边组本身不用动。
		if (SculkBlindnessClient.fadeFogStrength() > 0.0F) {
			return;
		}
		// 视觉自检（只在 -Dfull_funny.outlineSelftest=true 时生效）：把附近实体都标上。
		// ★ 必须在 outlineTargets() 之前跑，否则「场景里本来一个描边目标都没有」时永远开不了张。
		if (SELFTEST) {
			selftestMarkNearbyEntities(mc, player);
		}
		List<Entity> entities = SupernovaWarhammerClientGlow.outlineTargets();
		if (entities.isEmpty()) {
			return;
		}
		// 两个自定义着色器（MOD 总线注册）没就绪就整体不画，只警告一次：
		// 没有捕获着色器剪影出不来，没有边圈着色器副本全是废几何。
		if (!SupernovaOutlineShaderRegistration.ready()) {
			if (!warnedMissingShader) {
				warnedMissingShader = true;
				FullFunnyMod.LOGGER.warn("[snw-outline] custom shaders not registered, outline disabled");
			}
			return;
		}
		warnedMissingShader = false;

		LevelRenderState levelRenderState = event.getLevelRenderState();
		CameraRenderState cameraState = levelRenderState.cameraRenderState;
		Vec3 camPos = cameraState.pos;
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		TickRateManager tickRateManager = mc.level.tickRateManager();

		// ---------- 逐实体过前置检查，捕获 / 边圈共用同一份结果 ----------
		// 两层分开收集：标组生物（超新星巨锤）一套粗细，飞盘 / 被右键点名的生物另一套。
		List<Target> markTargets = new ArrayList<>(entities.size());
		List<Target> discTargets = new ArrayList<>(entities.size());
		List<Target> orbitTargets = new ArrayList<>(entities.size());
		List<Target> huntTargets = new ArrayList<>(entities.size());
		for (Entity entity : entities) {
			// 插值系数与原版 LevelRenderer 渲染实体逐实体一致（!tickRateManager.isEntityFrozen(entity)）。
			float partialTick = mc.getDeltaTracker()
					.getGameTimeDeltaPartialTick(!tickRateManager.isEntityFrozen(entity));
			// 和原版一样先问渲染器「这只现在该画吗」（视锥 + 渲染距离 + 实体自己的
			// shouldRender）。★ 与原版画本体用同一套条件，保证两者始终同步出现 / 消失。
			if (!dispatcher.shouldRender(entity, cameraState.cullFrustum, camPos.x, camPos.y, camPos.z)) {
				continue;
			}
			// 隐形的生物（喝隐身药 / 隐身影子 / 各种隐身手段）本体不画，
			// 轮廓描了等于替敌人开透视 —— 无论如何直接跳过。
			// isInvisibleTo 带队伍判定，isInvisible 补标志位兜底，宁可漏画不能多画。
			if (entity.isInvisibleTo(player) || entity.isInvisible()) {
				continue;
			}
			// ★ 边圈宽度是<b>按层</b>配置的：DISC_LAYER 用 discOutlineThicknessPixels，
			//   MARK_LAYER 用 outlineThicknessPixels。两者数值不同（默认见
			//   DEFAULT_DISC_OUTLINE_PIXELS / DEFAULT_OUTLINE_PIXELS）。
			//   ★ 生物以前只要被「额外描边」就进 DISC_LAYER，于是套上了给飞盘调的
			//     膨胀宽度 —— 描边离模型很远、在模型周围的空白处绕一圈，穿装备的怪最明显。
			//   现在按<b>实体类型</b>分桶：飞盘本体走 DISC_LAYER，其它生物走 MARK_LAYER，
			//   而「寻猎锁定的那只」单独走 HUNT_LAYER（固定 2 像素）。
			// ★ 环绕本体优先单独分桶：它必须独占一张剪影，不能和目标混在一起。
			List<Target> bucket;
			if (SupernovaWarhammerClientGlow.isOrbitBody(entity)) {
				bucket = orbitTargets;
			} else if (SupernovaWarhammerClientGlow.isHuntingOutline(entity)) {
				// ★ 寻猎目标单独一层：固定 2 像素，不吃飞盘本体的粗细配置。
				bucket = huntTargets;
			} else if (SupernovaWarhammerClientGlow.isExtraOutline(entity)) {
				bucket = discTargets;
			} else {
				bucket = markTargets;
			}
			// ★ 寻猎锁定目标必须是白色，不能跟着 EXTRA_OUTLINES 里的环绕紫走。
			//   这只实体常常同时是 OrbitTrailClient 登记的攻击目标，markColor() 会先读到
			//   紫色 D97AFE —— 旧代码就直接拿它当 HUNT_LAYER 的颜色，于是 2 像素白边
			//   变成 2 像素紫边（玩家截图反馈）。颜色按层决定，和 markColor() 解耦。
			int argb = bucket == huntTargets
					? SupernovaWarhammerClientGlow.DISC_OUTLINE_COLOR
					: (0xFF000000 | (SupernovaWarhammerClientGlow.markColor(entity) & 0xFFFFFF));
			bucket.add(new Target(entity, argb, partialTick));
		}

		// ---------- 第二步：边圈（★ 不在这里画，见类注释「怎么做到能遮挡」） ----------
		// 此刻生物一只都没画，主深度里只有方块。边圈自己不写深度，若现在画，之后画的
		// 每一只生物（前面的 / 后面的 / 带半透明外层的）都会盖掉它 —— 玩家反馈的
		// 「描边被后面的生物遮挡」「史莱姆描边显示不全」都是这个。所以存起来，等实体画完再画。
		captureLayer(MARK_LAYER, markTargets, mc, cameraState);
		captureLayer(DISC_LAYER, discTargets, mc, cameraState);
		captureLayer(ORBIT_LAYER, orbitTargets, mc, cameraState);
		captureLayer(HUNT_LAYER, huntTargets, mc, cameraState);
		if (player.tickCount % 100 == 0) {
			FullFunnyMod.LOGGER.info(
					"[snw-outline-diag] frame entities={} mark={} disc={} orbit={} hunt={} fog={} defer={} shader={} shadow={}",
					entities.size(), markTargets.size(), discTargets.size(), orbitTargets.size(), huntTargets.size(),
					SculkBlindnessClient.fadeFogStrength(), deferEdgePass(),
					SupernovaOutlineShaderRegistration.ready(), inShadowPass());
		}
		if (deferEdgePass() && !loggedDeferredPath) {
			loggedDeferredPath = true;
			FullFunnyMod.LOGGER.info("[snw-outline] shader pack / improved transparency active: "
					+ "edge pass deferred to AFTER_LEVEL");
		}
	}

	/** 捕获某一层（没内容 / 目标建不出来 / 一个几何都没提交 ⇒ 这一层本帧不画）。 */
	private static void captureLayer(Layer layer, List<Target> targets, Minecraft mc,
			CameraRenderState cameraState) {
		if (targets.isEmpty() || !ensureTarget(layer, mc)) {
			return;
		}
		clearTarget(layer);
		if (!captureTargets(layer, targets, mc, cameraState)) {
			return;
		}
		layer.pending = targets;
		layer.visible = true;
	}

	/**
	 * 边圈是否必须再往后推，推到 {@link RenderLevelStageEvent.AfterLevel}：
	 * <ul>
	 *   <li><b>光影包（Iris / Oculus）</b>：合成阶段注入在 {@code LevelRenderer#renderLevel} 的
	 *       {@code RETURN}，{@code renderLevel} 里画进去的一切都会被整幅覆盖；</li>
	 *   <li><b>改进透明（FABULOUS）</b>：{@code LevelRenderer#renderLevel} 会把半透明实体
	 *       画进独立的 {@code targets.translucent}，在 main pass<b>之后</b>才合成回主画面 ——
	 *       在 {@code AfterTranslucentFeatures} 画的边圈会被那层合成物盖住，
	 *       史莱姆那种半透明外壳又把描边洗淡一遍。这种画质下只能等合成完再画。</li>
	 * </ul>
	 * 两条都要读「本帧的设置」，逐帧判断（玩家可能中途切光影 / 切画质）。
	 */
	private static boolean deferEdgePass() {
		return shaderPackActive() || improvedTransparency();
	}

	/**
	 * 当前是否开了「改进透明」（FABULOUS）。
	 *
	 * <p>{@code Minecraft.useShaderTransparency()} 要读 {@code instance.gameRenderer}，
	 * 极端情况下（初始化中途 / 已销毁）会 NPE —— 当作没开，走正常路径，绝不因为一个画质
	 * 查询把整帧渲染带崩。
	 */
	private static boolean improvedTransparency() {
		try {
			return Minecraft.useShaderTransparency();
		} catch (RuntimeException exception) {
			FullFunnyMod.LOGGER.debug("[snw-outline] improved-transparency check failed", exception);
			return false;
		}
	}

	/**
	 * <b>正常路径的边圈</b>：{@link RenderLevelStageEvent.AfterTranslucentFeatures} 里
	 * 实体（含半透明外层）全部画完、主深度里已经有生物深度 ——
	 * 更近的生物挡住描边，更远的生物被描边压住，带半透明外层的生物描边是完整一圈。
	 *
	 * <p>光影包 / 改进透明时这里什么都不做，交给 {@link #onRenderLevelAfterLevel}。
	 */
	// 26.1.2：每个阶段是 RenderLevelStageEvent 的具体子类，监听器必须按子类注册。
	@SubscribeEvent
	public static void onRenderLevelAfterTranslucentFeatures(
			RenderLevelStageEvent.AfterTranslucentFeatures event) {
		if (deferEdgePass()) {
			return;
		}
		drawPendingEdgePass();
	}

	/**
	 * <b>推迟路径的边圈补画</b>：{@code AfterLevel} 在 Iris 合成 / 改进透明的合成之后、
	 * {@code GameRenderer} 清深度并画第一人称手之前 ——
	 * 这一刻往主画面上补描边，既不会被合成覆盖，主深度里也仍是场景深度，
	 * {@code LEQUAL} 能挡住墙后的描边；随后画的手持物 / GUI 又会正常盖住它。
	 *
	 * <p>正常路径已经在 {@code AfterTranslucentFeatures} 画过并清空了 pending，
	 * 所以这里只是一次「没东西就什么都不做」的兜底收尾（同时保证 pending 不跨帧残留）。
	 */
	// 同上：AfterLevel 阶段用它的具体子类注册。
	@SubscribeEvent
	public static void onRenderLevelAfterLevel(RenderLevelStageEvent.AfterLevel event) {
		drawPendingEdgePass();
	}

	/** 取走本帧待画的边圈并画掉（取走即清空，重复调用是空操作）。 */
	private static void drawPendingEdgePass() {
		Minecraft mc = Minecraft.getInstance();
		// ★ 上限压到 {@link #HUG_MAX_PIXELS}：超过它就是一圈外扩光晕而不是描边。
		drawLayerEdgePass(MARK_LAYER, mc, Math.min(outlinePixels(), HUG_MAX_PIXELS));
		drawLayerEdgePass(DISC_LAYER, mc, discOutlinePixels());
		// ★ 跟随本体（飞盘 / 三叉戟模型）用<b>配置原值</b>，不再被 HUG_MAX_PIXELS 压到 1.5：
		//   1.5 像素在多数 GUI 缩放下几乎看不出来，玩家报「跟随飞盘 / 三叉戟的模型描边丢了」。
		//   光晕的根因是 DISC_GLOW_RINGS（多圈更宽的淡边），那个已经清空，
		//   所以这里恢复原宽度不会再退化成外部光晕。
		drawLayerEdgePass(ORBIT_LAYER, mc, discOutlinePixels());
		// ★ 寻猎锁定的目标：玩家要求描边 2 像素，独立于飞盘粗细配置。
		drawLayerEdgePass(HUNT_LAYER, mc, HUNT_OUTLINE_PIXELS);
	}

	/** 取走某一层的待画内容并画掉；没有内容就是空操作。 */
	private static void drawLayerEdgePass(Layer layer, Minecraft mc, double pixels) {
		List<Target> targets = layer.pending;
		boolean visible = layer.visible;
		layer.pending = null;
		layer.visible = false;
		// ★ 玩家要求（最新）：打开物品栏等 GUI 时，紫色外轮廓<b>不能消失</b>。
		//   这里故意不判断 mc.screen —— 边圈画在世界渲染阶段（AfterTranslucentFeatures /
		//   AfterLevel），而 HUD 与 GUI 由原版在<b>世界之后</b>绘制，会正常盖在上面，
		//   所以既保留了轮廓，又不会覆盖 HUD。之前的 `if (mc.screen != null) return`
		//   会让界面打开时轮廓整片消失，已按玩家要求移除。
		if (targets == null || !visible || layer.target == null) {
			return;
		}
		if (layer == DISC_LAYER) {
			// 由外到内垫几圈更宽、更淡的同色边 ⇒ 实边外面散开的一层辉光
			for (double[] ring : DISC_GLOW_RINGS) {
				drawEdgePass(mc, layer, pixels * ring[0], (float) ring[1]);
			}
		}
		drawEdgePass(mc, layer, pixels, 1.0F);
	}

	/** 飞盘外轮廓的像素宽度（配置项，默认 3.5）；配置没加载好时兜底。 */
	private static double discOutlinePixels() {
		double pixels = FullFunnyConfig.discOutlineThicknessPixels();
		if (!(pixels > 0.0D)) {
			pixels = DEFAULT_DISC_OUTLINE_PIXELS;
		}
		return pixels;
	}

	/** 描边像素宽度（配置项，默认 3.0）；配置没加载好时兜底。 */
	private static double outlinePixels() {
		double outlinePixels = FullFunnyConfig.outlineThicknessPixels();
		if (!(outlinePixels > 0.0D)) {
			outlinePixels = DEFAULT_OUTLINE_PIXELS;
		}
		return outlinePixels;
	}

	// ------------------------------------------------------------------
	// 第一步：捕获（离屏剪影 = 纯标记色 + 实体深度）
	// ------------------------------------------------------------------

	/**
	 * 把整批标记生物画进剪影目标。
	 *
	 * <p>帧缓冲目标不靠渲染类型的输出分片切换，而是手动「存当前 override → 绑剪影目标 →
	 * 画 → 还原」：{@link RenderSystem#outputColorTextureOverride} /
	 * {@code outputDepthTextureOverride} 是 26.1.2 里<b>唯一</b>能把任意渲染类型的一次
	 * draw 重定向到指定纹理的钩子（{@code RenderType#draw} 内部就是先看这两个 override，
	 * 没有再退回渲染类型自己的 {@code OutputTarget}）。原版 {@code ENTITY_OUTLINE_BLIT}
	 * 之类也走这条路。（1.21.1 版是手抖 {@code _glBindFramebuffer}，26.1.2 不再暴露裸 GL。）
	 *
	 * @return 剪影里有没有东西（没有就不必画边圈）
	 */
	private static boolean captureTargets(Layer layer, List<Target> targets, Minecraft mc,
			CameraRenderState cameraState) {
		if (layer.target == null) {
			return false;
		}
		GpuTextureView colorView = layer.target.getColorTextureView();
		GpuTextureView depthView = layer.target.getDepthTextureView();
		if (colorView == null || depthView == null) {
			return false;
		}
		GpuTextureView previousColor = RenderSystem.outputColorTextureOverride;
		GpuTextureView previousDepth = RenderSystem.outputDepthTextureOverride;
		RenderSystem.outputColorTextureOverride = colorView;
		RenderSystem.outputDepthTextureOverride = depthView;
		// ★ 手动 push/pop（不用 renderWithPipelineModifier）：那个包装方法没有 finally，
		// 我们内部一旦抛异常，改造器会永久留在栈上，之后全世界的渲染都会被换着色器。
		RenderSystem.pushPipelineModifier(SupernovaOutlineShaderRegistration.CAPTURE_MODIFIER);
		boolean captured = false;
		try {
			for (Target target : targets) {
				captured |= captureTarget(target, mc, cameraState);
			}
			// 落批：这一步才真正把 outline 批次画进剪影目标（走的是改造过的 outline 管线）。
			try {
				outlineSource.endOutlineBatch();
			} catch (RuntimeException exception) {
				// 半截顶点 / 编译失败之类：本帧剪影作废，但换个新收集器，别让坏状态跨帧传染。
				FullFunnyMod.LOGGER.debug("[snw-outline] failed to flush outline batch", exception);
				reportFailure("flush outline batch", exception);
				outlineSource = new OutlineBufferSource();
				captured = false;
			}
		} finally {
			RenderSystem.popPipelineModifier();
			RenderSystem.outputColorTextureOverride = previousColor;
			RenderSystem.outputDepthTextureOverride = previousDepth;
			// 清掉复用容器里的引用（提交节点里握着 Model / state，别跨帧留住实体数据）。
			CAPTURE_STORAGE.clear();
		}
		return captured;
	}

	/**
	 * 把一只生物的模型「再画一遍」进剪影批次。
	 *
	 * <p>调用链和原版发光完全一致：{@code clearRenderState}（原版在 extract 阶段做）+
	 * {@code dispatcher.submit}（把几何变成 submit 节点）+ 原版特性渲染器（把节点变成顶点，
	 * 其中 {@code outlineColor != 0} 的那一遍进 {@link OutlineBufferSource}）。
	 * 区别只有两个：①outlineColor 换成这只生物的标记色；
	 * ②「正常那一遍」全部灌进 {@link #DISCARD_SOURCE}（我们只要 outline 那遍）。
	 *
	 * @return 这只生物有没有往剪影里真正提交几何
	 */
	private static boolean captureTarget(Target target, Minecraft mc, CameraRenderState cameraState) {
		Entity entity = target.entity();
		EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
		CapturingStorage storage = CAPTURE_STORAGE;
		storage.begin(target.argb());
		// 每只生物一份全新的 PoseStack，不跨生物 / 不跨帧复用：实体渲染图层里全是
		// pushPose / popPose，一旦中间抛异常（例如空消费者单例触发
		// VertexMultiConsumer "Duplicate delegates"），已经压进去的变换就没人弹出来。
		PoseStack poseStack = new PoseStack();
		boolean submitted = false;
		try {
			// 1) 提取渲染状态（原版 extract 阶段做的事；这里按需重新做一份，
			//    因为 EntityRenderState 不带实体引用，无法和原版的实体列表对上）。
			EntityRenderState state = dispatcher.extractEntity(entity, target.partialTick());
			// 1.5) 这只生物自己的贴图：半透明外壳（史莱姆那层半透明包裹块）没有 outline
			//      属性 ⇒ 不会被画进剪影 ⇒ 描边只画在内层（玩家反馈「只有内部发光」）。
			//      有了贴图就能给外壳换一份「带 outline 的等价渲染类型」，把它也画进剪影。
			storage.texture(entityTexture(dispatcher, entity, state));
			// 2) 提交：位置用「实体坐标 - 相机坐标」（相机相对坐标），和原版 submitEntities 一致。
			Vec3 camPos = cameraState.pos;
			dispatcher.submit(state, cameraState,
					state.x - camPos.x, state.y - camPos.y, state.z - camPos.z,
					poseStack, storage);
			// 3) 把节点变成顶点：outline 那一遍进 outlineSource（颜色由 setColor 逐实体定），
			//    正常那一遍全部丢弃。★ 遍历所有 order（地图 / 物品展示框会往 order(1) 里塞东西）。
			outlineSource.setColor(target.argb());
			ModelFeatureRenderer modelRenderer = MODEL_FEATURE_RENDERER;
			for (SubmitNodeCollection collection : storage.getSubmitsPerOrder().values()) {
				modelRenderer.renderSolid(collection, DISCARD_SOURCE, outlineSource, DISCARD_SOURCE);
				modelRenderer.renderTranslucent(collection, DISCARD_SOURCE, outlineSource, DISCARD_SOURCE);
				MODEL_PART_FEATURE_RENDERER.renderSolid(collection, DISCARD_SOURCE, outlineSource, DISCARD_SOURCE);
				MODEL_PART_FEATURE_RENDERER.renderTranslucent(collection, DISCARD_SOURCE, outlineSource,
						DISCARD_SOURCE);
				ITEM_FEATURE_RENDERER.renderSolid(collection, DISCARD_SOURCE, outlineSource);
				ITEM_FEATURE_RENDERER.renderTranslucent(collection, DISCARD_SOURCE, outlineSource);
				BlockStateModelSet blockStateModelSet = mc.getModelManager().getBlockStateModelSet();
				BLOCK_FEATURE_RENDERER.renderSolid(collection, DISCARD_SOURCE, blockStateModelSet, outlineSource,
						mc.gameRenderer.getGameRenderState().optionsRenderState);
				BLOCK_FEATURE_RENDERER.renderTranslucent(collection, DISCARD_SOURCE, blockStateModelSet,
						outlineSource, DISCARD_SOURCE, mc.gameRenderer.getGameRenderState().optionsRenderState);
				// 自定义几何（submitCustomGeometry）原版没有 outline 版本 ⇒ 进不了剪影，
				// 详见类注释「风险 / 差异」③（这也是刻意不做的事：自定义几何的顶点属性
				// 未必填满 POSITION_TEX_COLOR，硬灌进 outline 缓冲会抛异常、把整只生物的
				// 捕获带崩，比少一条光柱更糟）。
			}
			submitted = storage.hasOutlineSubmit();
		} catch (RuntimeException exception) {
			// 单只生物渲染崩了不该让整个世界渲染跟着崩（模组实体尤其容易在这里抛 NPE）；
			// 同时记下「这次剪影是残缺的」——新算法下残缺剪影只会让这只生物的描边少一块，
			// 不会像旧版那样「每一片都在剪影外 ⇒ 整只涂成实心色块」，所以不需要额外回滚。
			FullFunnyMod.LOGGER.debug("[snw-outline] failed to capture outline for {}", entity, exception);
			reportFailure("capture entity " + entity.getType(), exception);
			submitted = false;
		} finally {
			// 提交节点里握着 Model / EntityRenderState，用完就丢，别跨实体 / 跨帧留住实体数据。
			storage.clear();
		}
		return submitted;
	}

	/**
	 * 这只生物的贴图（{@code null} = 拿不到就放弃「外壳进剪影」这件事）。
	 *
	 * <p>用途只有一个：给<b>没有 outline 属性</b>的半透明外壳换一份「带 outline 的等价
	 * 渲染类型」。外壳自己那张贴图拿不到（26.1.2 的 {@code RenderType.state} 是 private、
	 * 没有 getter，{@code RenderSetup.getTextures()} 只给 GpuTextureView），
	 * 只有生物自己的贴图能通过 {@code LivingEntityRenderer#getTextureLocation} 拿到 ——
	 * 对史莱姆这类外壳生物，外壳用的就是同一张贴图。
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	private static @Nullable Identifier entityTexture(EntityRenderDispatcher dispatcher, Entity entity,
			EntityRenderState state) {
		try {
			EntityRenderer renderer = dispatcher.getRenderer(entity);
			// LivingEntityRenderer 的贴图方法吃的是 LivingEntityRenderState（生物的状态都是它的子类）。
			if (renderer instanceof LivingEntityRenderer living && state instanceof LivingEntityRenderState livingState) {
				return living.getTextureLocation(livingState);
			}
		} catch (RuntimeException exception) {
			FullFunnyMod.LOGGER.debug("[snw-outline] failed to resolve entity texture", exception);
		}
		return null;
	}

	/**
	 * 收集 submit 节点、并把 {@code outlineColor} 强制成标记色的存储。
	 *
	 * <p>为什么要改 outlineColor：原版特性渲染器只有在
	 * {@code submit.outlineColor() != 0 && 渲染类型有 outline} 时才会把几何<b>再画一遍</b>
	 * 进 outline 缓冲。原版这个值来自 {@code EntityRenderState.outlineColor}（只有发光实体或
	 * {@code hasCustomOutlineRendering} 的方块实体才有），我们借同一个通道用标记色点亮它。
	 *
	 * <p>同时统计「有没有任何一个提交真的带 outline 属性」：没有 outline 属性的渲染类型
	 * （附魔闪光、模组自建的普通类型）会被原版静默跳过，此时这只生物在剪影里就是空的。
	 */
	private static final class CapturingStorage extends SubmitNodeStorage {
		private int markColor;
		private boolean outlineSubmit;
		/** 这只生物的贴图：给半透明外壳换「带 outline 的等价渲染类型」时要用。 */
		private @Nullable Identifier entityTexture;

		/**
		 * 自己持有的 order 表：{@link #order(int)} 返回 {@link CapturingCollection}（而不是原版
		 * 的 SubmitNodeCollection），史莱姆外层那类走 {@code collector.order(n).submitModel(...)}
		 * 的分层渲染才会经过我们的替换逻辑。
		 *
		 * <p>26.1.2 的坑：{@code SubmitNodeStorage.order(int)} 内部用 {@code computeIfAbsent}
		 * 造的是原版 SubmitNodeCollection，它自己 implements OrderedSubmitNodeCollector ——
		 * 所以只覆盖 {@code SubmitNodeStorage.submitModel} 拦不住分层提交（玩家反馈的
		 * 「标记史莱姆只有内部发光」就是这么来的）。
		 */
		private final Int2ObjectAVLTreeMap<SubmitNodeCollection> captureOrders = new Int2ObjectAVLTreeMap<>();

		@Override
		public SubmitNodeCollection order(int order) {
			return this.captureOrders.computeIfAbsent(order, ignored -> new CapturingCollection(this));
		}

		@Override
		public Int2ObjectAVLTreeMap<SubmitNodeCollection> getSubmitsPerOrder() {
			return this.captureOrders;
		}

		@Override
		public void clear() {
			super.clear();
			this.captureOrders.clear();
		}

		private void begin(int color) {
			this.markColor = color;
			this.outlineSubmit = false;
			this.entityTexture = null;
		}

		/** 提取完渲染状态后补上这只生物的贴图（见 {@link #entityTexture}）。 */
		private void texture(@Nullable Identifier texture) {
			this.entityTexture = texture;
		}

		private boolean hasOutlineSubmit() {
			return this.outlineSubmit;
		}

		private void affectsOutline(RenderType renderType) {
			if (renderType.isOutline() || renderType.outline().isPresent()) {
				this.outlineSubmit = true;
			}
		}

		/**
		 * <b>把「没有 outline 属性」的半透明渲染类型换成带 outline 的等价类型。</b>
		 *
		 * <p>为什么：原版特性渲染器（{@code ModelFeatureRenderer#renderModel}）只在
		 * {@code outlineColor != 0 && (渲染类型有 outline || 它本身就是 outline 类型)} 时
		 * 才把几何<b>再画一遍</b>进 outline 缓冲。而 26.1.2 的半透明实体类型
		 * （{@code entityTranslucent} / {@code entityTranslucentEmissive}）默认
		 * {@code OutlineProperty.NONE} ⇒ <b>半透明外壳永远进不了剪影</b>。
		 * 史莱姆就是典型：外壳（{@code SlimeOuterLayer}）是半透明的、内层方块是 cutout 的
		 * ⇒ 剪影里只有内层 ⇒ 描边画在壳里面（玩家反馈「只有内部发光」）。
		 *
		 * <p>换法：{@code RenderTypes.entityTranslucent(texture, true)} —— 管线完全一样，
		 * 只是把 outline 属性打开（{@code AFFECTS_OUTLINE}），原版就会把这份几何也画进
		 * outline 缓冲，剪影于是变成外壳的轮廓，描边就落在外面那层包裹块上。
		 *
		 * <p>只处理半透明（{@code hasBlending}）的类型：实心 / cutout 的部分本来就有
		 * outline 属性（{@code entityCutout} 默认就是 {@code AFFECTS_OUTLINE}），
		 * 不用动；物品 / 方块提交走的是别的通道，也不要碰。
		 */
		private RenderType outlineCapable(RenderType renderType) {
			if (renderType.isOutline() || renderType.outline().isPresent()) {
				// 本来就能进剪影，原样保留。
				return renderType;
			}
			if (!renderType.hasBlending() || this.entityTexture == null) {
				return renderType;
			}
			// ★★ 只有「本来就用这只生物自己的贴图」的半透明层才配一份带 outline 的等价类型。
			//   旧逻辑把<b>所有</b>混合层都换成 entityTranslucent(entityTexture) —— 对史莱姆
			//   外层（用的就是本体贴图）是对的；但很多生物还有「帽子 / 发光 / 伤害覆盖」
			//   之类的混合层，它们用的是<b>另一张贴图</b>（甚至是透明的）。硬换成本体贴图后，
			//   那片几何会按本体贴图在同样 UV 上的内容被填成实心剪影 ——
			//   玩家截图里「头部悬空一圈紫色矩形」就是帽子层被这样误捕获出来的：
			//   帽子几何比头大一圈，本体贴图在那片 UV 上又是不透明的，于是描边沿着帽子的
			//   立方体走，和实际可见的头完全对不上。
			//   RenderTypes.entityTranslucent 是按贴图 memoize 的，所以对象身份比较就能
			//   判断「这一层用的是不是本体贴图」；不是的话原样返回（不进剪影）。
			RenderType sameTextureTranslucent = RenderTypes.entityTranslucent(this.entityTexture);
			if (renderType != sameTextureTranslucent) {
				return renderType;
			}
			return RenderTypes.entityTranslucent(this.entityTexture, true);
		}

		@Override
		public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
				int lightCoords, int overlayCoords, int tintedColor, @Nullable TextureAtlasSprite sprite,
				int outlineColor, ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay) {
			RenderType effective = this.outlineCapable(renderType);
			this.affectsOutline(effective);
			super.submitModel(model, state, poseStack, effective, lightCoords, overlayCoords, tintedColor, sprite,
					this.markColor, crumblingOverlay);
		}

		@Override
		public void submitModelPart(ModelPart modelPart, PoseStack poseStack, RenderType renderType,
				int lightCoords, int overlayCoords, @Nullable TextureAtlasSprite sprite, boolean sheeted,
				boolean hasFoil, int tintedColor, ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay,
				int outlineColor) {
			RenderType effective = this.outlineCapable(renderType);
			this.affectsOutline(effective);
			super.submitModelPart(modelPart, poseStack, effective, lightCoords, overlayCoords, sprite, sheeted,
					hasFoil, tintedColor, crumblingOverlay, this.markColor);
		}

		@Override
		public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords,
				int overlayCoords, int outlineColor, int[] tintLayers, List<BakedQuad> quads,
				ItemStackRenderState.FoilType foilType) {
			// ★ 物品的 outline 版本由 ItemFeatureRenderer 直接 getBuffer 拿，它<b>不检查</b>
			// 渲染类型有没有 outline 属性 ⇒ 模组物品用普通类型（尤其是附魔闪光 foil 用的
			// glint 类型没有 outline）时会抛 IllegalStateException("Can't render an outline for
			// this rendertype!")。旧代码为此把「有任何一个 quad 没有 outline」的整条提交丢掉，
			// 于是<b>附魔过的装备 / 手持物整件不进剪影</b>，描边就漏掉那一块，看起来像
			// 「穿装备的怪描边露出一截」（玩家反馈：同样装备换一只没附魔的就正常）。
			// 现在只过滤掉没有 outline 的 quad（主要是 foil），保留本体 quad 进剪影；
			// foilType 强制 NONE，避免 ItemFeatureRenderer 再去找那条无 outline 的 glint 缓冲。
			List<BakedQuad> outlineQuads = new ArrayList<>(quads.size());
			for (BakedQuad quad : quads) {
				RenderType itemType = quad.materialInfo().itemRenderType();
				if (itemType != null && (itemType.isOutline() || itemType.outline().isPresent())) {
					outlineQuads.add(quad);
				}
			}
			if (outlineQuads.isEmpty()) {
				return;
			}
			this.outlineSubmit = true;
			super.submitItem(poseStack, displayContext, lightCoords, overlayCoords, this.markColor, tintLayers,
					outlineQuads, ItemStackRenderState.FoilType.NONE);
		}

		@Override
		public void submitBlockModel(PoseStack poseStack, RenderType renderType, List<BlockStateModelPart> modelParts,
				int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor) {
			// 同上：BlockFeatureRenderer#renderBlockModelSubmits 也无条件 getBuffer。
			if (!(renderType.isOutline() || renderType.outline().isPresent())) {
				return;
			}
			this.outlineSubmit = true;
			super.submitBlockModel(poseStack, renderType, modelParts, tintLayers, lightCoords, overlayCoords,
					this.markColor);
		}

		/**
		 * <b>order(n) 返回的收集器</b>：覆盖 {@code submitModel} / {@code submitModelPart}，
		 * 让走分层路径的提交（史莱姆外层、村民背包物品、盔甲层……）也经过 outline 替换。
		 *
		 * <p>这是这次修复的关键 —— 上一版只在 {@code CapturingStorage}（父类）上覆盖，
		 * 而分层提交直接落到 {@code SubmitNodeCollection} 自己的方法，绕过父类覆盖。
		 */
		private final class CapturingCollection extends SubmitNodeCollection {
			private CapturingCollection(SubmitNodeStorage storage) {
				super(storage);
			}

			@Override
			public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
					int lightCoords, int overlayCoords, int tintedColor, @Nullable TextureAtlasSprite sprite,
					int outlineColor, ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay) {
				RenderType effective = outlineCapable(renderType);
				affectsOutline(effective);
				super.submitModel(model, state, poseStack, effective, lightCoords, overlayCoords, tintedColor,
						sprite, markColor, crumblingOverlay);
			}

			@Override
			public void submitModelPart(ModelPart modelPart, PoseStack poseStack, RenderType renderType,
					int lightCoords, int overlayCoords, @Nullable TextureAtlasSprite sprite, boolean sheeted,
					boolean hasFoil, int tintedColor, ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay,
					int outlineColor) {
				RenderType effective = outlineCapable(renderType);
				affectsOutline(effective);
				super.submitModelPart(modelPart, poseStack, effective, lightCoords, overlayCoords, sprite, sheeted,
						hasFoil, tintedColor, crumblingOverlay, markColor);
			}
		}
	}

	// ------------------------------------------------------------------
	// 第二步：边圈（一次全屏三角形，八方向回流 + 深度测试）
	// ------------------------------------------------------------------

	/** 边圈参数 UBO（std140 vec4：x = 描边像素宽度，y = 描边不透明度）。 */
	@Nullable
	private static GpuBuffer edgeParamsBuffer;
	/** 上次写进 UBO 的「像素宽度 + 浓度」（都没变就不重复上传）。 */
	private static double edgeParamsWritten = Double.NaN;
	private static float edgeParamsAlphaWritten = Float.NaN;

	/**
	 * 把描边参数写进 UBO（宽度变了才传）。
	 *
	 * <p>1.21.1 版靠 {@code RenderSystem.setShaderColor(1,1,1,OUTLINE_ALPHA/255)} 给
	 * {@code ColorModulator} 设不透明度；26.1.2 的 {@code RenderType#draw} 把
	 * {@code DynamicTransforms.ColorModulator} <b>硬编码成 (1,1,1,1)</b>，
	 * 全局着色器颜色这个概念整个没了，所以不透明度改成我们自己的 uniform。
	 */
	private static void writeEdgeParams(double outlinePixels, float alphaScale) {
		if (edgeParamsBuffer == null) {
			edgeParamsBuffer = RenderSystem.getDevice().createBuffer(
					() -> "full_funny supernova edge params",
					GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
					EDGE_PARAM_UBO_SIZE);
			edgeParamsWritten = Double.NaN;
			edgeParamsAlphaWritten = Float.NaN;
		}
		if (edgeParamsWritten == outlinePixels && edgeParamsAlphaWritten == alphaScale) {
			return;
		}
		MemoryStack stack = MemoryStack.stackPush();
		try {
			float alpha = OUTLINE_ALPHA / 255.0F * Mth.clamp(alphaScale, 0.0F, 1.0F);
			ByteBuffer data = Std140Builder.onStack(stack, EDGE_PARAM_UBO_SIZE)
					.putVec4((float) outlinePixels, alpha, 0.0F, 0.0F)
					.get();
			RenderSystem.getDevice().createCommandEncoder().writeToBuffer(edgeParamsBuffer.slice(), data);
			edgeParamsWritten = outlinePixels;
			edgeParamsAlphaWritten = alphaScale;
		} finally {
			stack.pop();
		}
	}

	/**
	 * 边圈绘制主体（两条路径共用）：一个全屏三角形，读剪影颜色 + 剪影深度，输出到
	 * 当前绑定的帧缓冲（主画面）。
	 *
	 * <p>为什么不再需要「8 个方向各画一批、每批换投影矩阵」：偏移在片元里按屏幕 UV 做，
	 * 一个 pass 就能同时覆盖八个方向（详见类注释「算法差异」）。也因此
	 * 1.21.1 版那个 {@code shiftInNdc}（把「w 行」乘 Δ 加进 x/y 行来恒定像素宽度）整段不需要了。
	 *
	 * <p>深度：{@code gl_FragDepth} 由片元着色器写成「源像素处的实体深度」，配合
	 * 管线的 {@code LEQUAL} + 不写深度 ⇒ 墙 / 更近的生物挡住描边，且不污染场景深度。
	 */
	private static void drawEdgePass(Minecraft mc, Layer layer, double outlinePixels, float alphaScale) {
		if (layer.target == null) {
			return;
		}
		GpuTextureView silhouetteColor = layer.target.getColorTextureView();
		GpuTextureView silhouetteDepth = layer.target.getDepthTextureView();
		if (silhouetteColor == null || silhouetteDepth == null) {
			return;
		}
		// 输出目标：跟随 override（NeoForge / Iris 之类把当前 target 换掉时跟着它走，
		// 和 1.21.1 版「进 / 出都什么都不做、画进当下绑着的帧缓冲」同一个语义）。
		RenderTarget main = mc.getMainRenderTarget();
		GpuTextureView colorView = RenderSystem.outputColorTextureOverride != null
				? RenderSystem.outputColorTextureOverride
				: main.getColorTextureView();
		GpuTextureView depthView = RenderSystem.outputDepthTextureOverride != null
				? RenderSystem.outputDepthTextureOverride
				: main.getDepthTextureView();
		if (colorView == null || depthView == null) {
			return;
		}
		writeEdgeParams(outlinePixels, alphaScale);
		GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		try (RenderPass pass = RenderSystem.getDevice()
				.createCommandEncoder()
				.createRenderPass(() -> layer.passName,
						colorView, OptionalInt.empty(), depthView, OptionalDouble.empty())) {
			pass.setPipeline(SupernovaOutlineShaderRegistration.edgePipeline());
			pass.setUniform("SupernovaParams", edgeParamsBuffer.slice());
			// Sampler0 = 剪影颜色（RGB = 标记色，A = 可见像素）
			// Sampler1 = 剪影深度（= 该像素标记实体的真实深度）
			// ★ NEAREST：描边是逐像素判定，插值会让「内部 / 外部」的边界糊掉。
			pass.bindTexture("Sampler0", silhouetteColor, nearest);
			pass.bindTexture("Sampler1", silhouetteDepth, nearest);
			// 全屏三角形（VertexFormat.EMPTY，顶点全靠 gl_VertexID），和原版 screenquad 一样。
			pass.draw(0, 3);
		}
	}
}
