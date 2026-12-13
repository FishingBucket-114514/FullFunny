package full_funny.client;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.mojang.math.Transformation;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import it.unimi.dsi.fastutil.ints.IntList;

import net.minecraft.client.color.item.ItemTintSource;
import net.minecraft.client.color.item.ItemTintSources;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.NeoForgeRenderTypes;
import net.neoforged.neoforge.client.event.RegisterItemModelsEvent;
import net.neoforged.neoforge.client.model.quad.BakedColors;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import full_funny.FullFunnyMod;
import full_funny.entity.WhirlwindLauncherEntity;

/**
 * 「旋风发射器」物品的自定义物品模型（MC 26.1.2 的 {@link ItemModel} 路线）。
 *
 * <p><b>它只做一件事：把 {@code models/item/whirlwind_launcher.json} 里的两个 element 分成两趟画。</b>
 * <ol>
 *   <li><b>本体 {@code body}</b>：用原版那一套 RenderType 照常画（几何、display 变换、光照、位置完全不变）。</li>
 *   <li><b>高亮 {@code highlight}</b>：换成 <b>emissive（自发光）</b> 的 RenderType 再画一遍，
 *       于是它在<b>开光影（Iris/OptiFine）时也会发光</b>、在黑暗里也不会被 lightmap 压暗。</li>
 * </ol>
 *
 * <h2>★ 26.1.2 移植说明（与 1.21.1 的 BEWLR 实现的差异）</h2>
 * <p>1.21.1 用的是 NeoForge 的 {@code BlockEntityWithoutLevelRenderer}：自己拿 {@code BakedModel}、
 * 自己遍历 {@code getQuads}、自己 {@code buffer.getBuffer(自建 RenderType)} 画两趟。26.1.2 里
 * 那套 API 整体不存在了（BEWLR / {@code MultiBufferSource} / {@code RenderStateShard} 组合式
 * {@code RenderType.create} / {@code BakedQuad#getVertices} 全部消失）。新范式：
 * <ul>
 *   <li>{@code assets/full_funny/items/whirlwind_launcher.json} 写
 *       {@code "model": {"type": "full_funny:whirlwind_launcher_emissive", "model": "full_funny:item/whirlwind_launcher"}}；</li>
 *   <li>本类就是这个 {@code type} 对应的 {@link ItemModel}：{@code bake} 阶段把子模型烘成
 *       {@link QuadCollection}，按 {@code tintindex} 分成「本体 / 高亮」两组，并把高亮那一组的
 *       {@link BakedQuad.MaterialInfo} 换成<b>自发光 RenderType + 顶点光照 15</b>；</li>
 *   <li>{@code update} 阶段把两组四边形按原顺序放进 {@link ItemStackRenderState.LayerRenderState}，
 *       <b>真正提交 draw call 的是原版 {@code ItemFeatureRenderer}</b> —— 它逐面按
 *       {@code materialInfo().itemRenderType()} 选 RenderType，RenderType 一变就先 flush 上一批，
 *       所以「先本体、后高亮」的到达顺序照旧成立。</li>
 * </ul>
 * <p>等价关系（1.21.1 → 26.1.2）：
 * <table border="1">
 *   <caption>逐项对照</caption>
 *   <tr><th>1.21.1</th><th>26.1.2</th></tr>
 *   <tr><td>{@code model.getQuads(null, dir, random)} 逐方向遍历</td><td>烘焙期一次性拿 {@link QuadCollection#getAll()}</td></tr>
 *   <tr><td>{@code quad.isTinted()} 分组</td><td>{@code quad.materialInfo().isTinted()} 分组（{@code tintIndex != -1}）</td></tr>
 *   <tr><td>自建 RenderType（自发光 shader + {@code CULL}）</td><td>{@code NeoForgeRenderTypes.getItemTranslucentUnlit(图集)}（自发光/无方向光照的物品管线，默认就开剔除）</td></tr>
 *   <tr><td>顶点光照手写 {@code LightTexture.FULL_BRIGHT}</td><td>四边形属性 {@code MaterialInfo#lightEmission = 15} ⇒ 顶点写入时自动抬到 15/15</td></tr>
 *   <tr><td>顶点色手写 {@code putBulkData(..., TINT, ALPHA, ...)}</td><td>顶点烘焙色 {@link BakedColors} × {@link #HIGHLIGHT_COLOR}</td></tr>
 *   <tr><td>附魔光效手写 {@code getFoilBufferDirect}</td><td>{@code LayerRenderState#setFoilType}，原版自己叠</td></tr>
 * </table>
 * <p><b>唯一的行为差异（需知悉）：</b>1.21.1 自建的高亮 RenderType 是
 * {@code COLOR_WRITE}（<b>只写颜色、不写深度</b>），而 26.1.2 用的物品管线是
 * {@code DepthStencilState.DEFAULT}（<b>写深度</b>）。两者都开启背面剔除，所以「只在本体轮廓外
 * 成环」这个关键观感完全一致；差别只在那一圈高亮现在会写深度，理论上可能挡住
 * <i>之后</i>画的、恰好位于它后面的半透明物体（原版半透明是按距离从远到近画的，
 * 所以实际几乎观察不到）。
 *
 * <h2>★ 2026-10-17：删掉了代码画的 18³「淡蓝白外壳」（历史，仍然有效）</h2>
 * <p>之前这个类在画完本体后，还会用 {@code RenderType} 现搭一个 18x18x18、颜色 {@code 0xBFCEE7}
 * （{@code WhirlwindLauncherEntity.DEFAULT_TEAM_COLOR}）、透明度 0.25 的立方体外壳。玩家要的就是
 * <b>删掉那层壳</b>：它在手持时明显是「本体外多的一层淡蓝白罩子」。那次删除同时把
 * {@code SHELL_*} 常量、{@code ShellSkin}/{@code ShellTextureMode}、{@code resolveSkin}/{@code atlasSprite}/
 * {@code createShellRenderType} 以及那个为了「真正关掉深度测试」而自建的 {@code RenderStateShard}
 * 一并去掉了（本类不再需要任何「关深度测试」的技巧）。
 *
 * <h2>现在的「发光」来自哪里：模型自带的 highlight element</h2>
 * <p>模型里本来就有一个 {@code highlight} element（{@code from:[17,17,17]} {@code to:[-1,-1,-1]}，
 * 即一个 18³ 的<b>由内向外翻转</b>的立方体）。翻转 + 开启背面剔除 ⇒ 从外面看只有<b>背面</b>
 * （朝内法线）会通过剔除；那些面又被本体挡住 ⇒ 最终只在<b>本体轮廓外那 1 像素的一圈</b>可见。
 * 这就是模型上那圈淡灰蓝色高亮（贴图里那块 {@code 0x99A1AE} 的纯色区域）。
 *
 * <p>本次要的「让 highlight 发光」，做法就是<b>把这一圈从「受光照影响的普通面」升级成「自发光面」</b>：
 * 几何、UV、颜色都不动，只换 RenderType 和顶点光照。这样：
 * <ul>
 *   <li>原版（无光影）：观感几乎不变，但在黑暗里高亮<b>不再变暗</b>，像自己会发光；</li>
 *   <li>开光影：顶点写的是 15/15（= 1.21.1 的 {@code LightTexture.FULL_BRIGHT}），
 *       绝大多数光影包的实体/物品通路仍会按 lightmap 取亮，于是这一圈始终取到「最亮」那一格 ⇒
 *       <b>高亮在光影下依然亮</b>。这一招是纯数据（四边形属性），不需要自定义 shader、不需要 mixin。</li>
 * </ul>
 *
 * <h2>怎么把两个 element 分开：用 {@code tintindex}</h2>
 * <p>两个 element 用的是同一张贴图（{@code #2}），没法靠贴图 sprite 区分；几何大小倒是不同，但用几何判断太脆。
 * 所以给模型里 {@code highlight} 的 6 个面加一个 {@code "tintindex": 0}（{@code body} 的 6 个面不加），
 * 烘焙成 {@link BakedQuad} 后：
 * <ul>
 *   <li>{@code body} ⇒ {@code materialInfo().isTinted() == false}（{@code tintIndex == -1}）⇒ 走<b>第 1 趟</b>（原版 RenderType）；</li>
 *   <li>{@code highlight} ⇒ {@code materialInfo().isTinted() == true} ⇒ 走<b>第 2 趟</b>（自发光 RenderType）。</li>
 * </ul>
 * <p>物品颜色表（{@code ItemColors} / 26.1.2 的 {@code ItemTintSource}）里没有注册本物品，所以这个
 * {@code tintindex} 不会被任何「染色」逻辑吃掉（{@code tintLayers} 为空 ⇒ 顶点色按 -1 白色算）。
 *
 * <h2>「自发光」的两道保险</h2>
 * <ol>
 *   <li><b>换成自发光管线</b>：{@code NeoForgeRenderTypes.getItemTranslucentUnlit(...)} 用的是
 *       {@code neoforge:core/item_unlit} 顶点着色器 —— 不做方向光照，颜色 = 贴图 × 顶点色；</li>
 *   <li><b>顶点光照写满</b>：{@code MaterialInfo#lightEmission = 15} ⇒
 *       {@code LightCoordsUtil.lightCoordsWithEmission(...)} 把方块光/天光都抬到 15。</li>
 * </ol>
 *
 * <h2>★ 高亮面为什么必须开背面剔除</h2>
 * <p>highlight 是一个「由内向外翻转」的立方体：它的近面比本体<b>更靠前</b>。
 * 如果像原版 {@code entity_translucent_emissive} 那样 {@code NO_CULL}，近面会被提交，
 * 深度测试（LEQUAL）通过 ⇒ 整块高亮面盖在本体上（又变成「一层罩子」），这就违背了目的。
 * 26.1.2 用的物品管线（{@code ITEM_TRANSLUCENT} 家族）<b>默认就是开剔除的</b>
 * （{@code RenderPipeline.Builder#build()} 里 {@code cull.orElse(true)}），所以不需要再像 1.21.1
 * 那样自建 RenderType 去把 {@code NO_CULL} 换成 {@code CULL}。
 *
 * <h2>深度 / 混合 / 绘制顺序</h2>
 * <ul>
 *   <li><b>先本体、后高亮</b>：四边形按「本体 → 高亮」顺序排在同一次提交里；原版提交时按 RenderType 分批，
 *       RenderType 一变就先 flush，所以到达 GPU 的顺序一定是「本体 → 高亮」。</li>
 *   <li>本体那条 RenderType（{@code Sheets.translucentBlockItemSheet()}）<b>写深度</b>，
 *       所以第 2 趟的自发光面在本体轮廓内会被深度测试挡掉，只在轮廓外成环。</li>
 *   <li>顶点光照抬到 15/15 ⇒ 在仍按 lightmap 取亮的光影 shader 下也最亮。</li>
 * </ul>
 *
 * <h2>坐标系</h2>
 * <p>display 变换（{@code models/item/whirlwind_launcher.json} 的 {@code display} 块）由本类通过
 * {@link ModelRenderProperties} 原样交给原版；原版在提交前先应用 display 变换、再
 * {@code translate(-0.5, -0.5, -0.5)}。传进来时：<b>1.0 = 16 像素</b>，原点 = 方块正中心。
 * 本类不额外做任何变换，本体的位置/尺寸/朝向/光照与「没有自定义模型时」完全一致。
 *
 * <h2>附魔光效</h2>
 * <p>与实体形态（{@code WhirlwindLauncherRenderer}）保持一致：本体 + 旋风都描上附魔光效。
 * 物品形态没有实体的同步字段，读的是 {@code CUSTOM_DATA} 里的 {@code Ammo}（取回方块后仍带着改装物）。
 * 26.1.2 里不再手写 foil buffer，而是给渲染层设 {@code FoilType.STANDARD}，由原版叠加。
 *
 * <h2>⚠️ 历史备注一：「按 E 打开物品栏崩溃」与本类无关（栈可证）</h2>
 * <p>那次崩溃是 {@code FullFunnyTabAdditions} 把同一个物品往创造标签页里 accept 了两次 —— NeoForge 的
 * {@code BuildCreativeModeTabContentsEvent#accept} 对已存在条目直接抛
 * {@code IllegalArgumentException: Itemstack 1 full_funny:whirlwind_launcher already exists in the tab's list}，
 * 栈里<b>没有</b>本类的任何帧（详见那个类）。
 *
 * <h2>⚠️ 历史备注二：1.21.1 里 BEWLR 之所以会被调用，靠的是包装器正确覆盖 {@code applyTransform}</h2>
 * <p>1.21.1 要靠 {@code ModelEvent.ModifyBakingResult} 把烘焙模型包一层、覆盖
 * {@code isCustomRenderer()} 才会进 BEWLR；而 {@code BakedModelWrapper#applyTransform} 会把包装器
 * 换回原模型，旗子当场丢失。这条整链路（{@code IClientItemExtensions#getCustomRenderer}、
 * {@code BakedModel#isCustomRenderer}、{@code applyTransform}）在 26.1.2 <b>已经不存在</b>，
 * 换成了「items JSON 里写哪个 {@code type}」。所以本类不再需要任何烘焙结果事件。
 *
 * <p>⚠️ 本类只在物理客户端加载：入口是本类自己的 {@code @EventBusSubscriber(value = Dist.CLIENT)}，
 * 服务端永远不会碰它。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class WhirlwindLauncherItemRenderer implements ItemModel {

	/** 物品模型 JSON 里用的类型名：{@code "type": "full_funny:whirlwind_launcher_emissive"}。 */
	public static final Identifier MODEL_TYPE = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "whirlwind_launcher_emissive");

	/** 诊断开关：<b>默认开</b>。每种 display 上下文第一次进来时打两行日志：
	 *  第 1 行在 {@link #update} 入口（证明这个自定义物品模型真的被用上了），
	 *  第 2 行证明高亮那一组四边形真的进了渲染状态（带四边形数量 / RenderType / 光照）。
	 *  每种上下文只打一次，进游戏转一圈最多 ~16 行，不刷屏。 */
	private static final boolean DEBUG_LOG_CONTEXTS = true;

	/** 已经打过「进入自定义物品模型」日志的上下文（每种只打一次，避免刷屏）。 */
	private static final Set<ItemDisplayContext> LOGGED_CONTEXTS = EnumSet.noneOf(ItemDisplayContext.class);

	/** 已经打过「画高亮」日志的上下文（每种只打一次，避免刷屏）。 */
	private static final Set<ItemDisplayContext> LOGGED_HIGHLIGHT_CONTEXTS = EnumSet.noneOf(ItemDisplayContext.class);

	/** 高亮四边形用的顶点 RGB（1,1,1 = 完全交给模型贴图自己的颜色，不改观感）。 */
	private static final float HIGHLIGHT_TINT = 1.0F;

	/** 高亮四边形的不透明度（1.0 = 与模型贴图里的 alpha 一致）。想更透/更弱可以调小。 */
	private static final float HIGHLIGHT_ALPHA = 1.0F;

	/** 高亮顶点颜色的乘数：等价于 1.21.1 的 {@code putBulkData(..., HIGHLIGHT_TINT, HIGHLIGHT_TINT, HIGHLIGHT_TINT, HIGHLIGHT_ALPHA, ...)}。 */
	private static final int HIGHLIGHT_COLOR = ((int) (HIGHLIGHT_ALPHA * 255.0F) << 24)
			| ((int) (HIGHLIGHT_TINT * 255.0F) << 16)
			| ((int) (HIGHLIGHT_TINT * 255.0F) << 8)
			| (int) (HIGHLIGHT_TINT * 255.0F);

	/** 高亮顶点光照的抬升值：15 = 方块光 15 / 天光 15（原 1.21.1 的 {@code LightTexture.FULL_BRIGHT}）。 */
	private static final int HIGHLIGHT_EMISSION = 15;

	/** 本体（非高亮面）。 */
	private final List<BakedQuad> bodyQuads;

	/** 高亮面（已换成自发光 RenderType + 顶点光照 15）。 */
	private final List<BakedQuad> highlightQuads;

	/**
	 * 高亮面的「GUI 版」：只把顶点光照抬到 15、关掉方向光照，<b>RenderType 沿用原版</b>。
	 *
	 * <p>{@code NeoForgeRenderTypes.getItemTranslucentUnlit} 的 RenderType 带
	 * {@code OutputTarget.ITEM_ENTITY_TARGET}（世界里的 3D 掉落物/展示框目标），GUI（2D 渲染状态）里
	 * 这些面不会被合成，表现为物品在 GUI 中「缺了一块 / 像被挡住」。
	 */
	private final List<BakedQuad> highlightQuadsGui;

	/** 模型 {@code tints} 块给出的染色源（本物品没有，保持为空；为与 {@code minecraft:model} 等价而保留）。 */
	private final List<ItemTintSource> tints;

	/** 模型 {@code display} 变换 / 粒子贴图 / gui_light（原样转交给原版）。 */
	private final ModelRenderProperties properties;

	/** 物品模型 JSON 上的 {@code transformation}（与 {@code display} 相乘）。 */
	private final Matrix4fc transformation;

	/** GUI 里算包围盒用。 */
	private final Vector3fc[] extents;

	/** 子模型里所有四边形（本体 + 高亮），只用来算 extents / 动画面标记。 */
	private final QuadCollection bakedQuads;

	private WhirlwindLauncherItemRenderer(List<ItemTintSource> tints, QuadCollection bakedQuads, ModelRenderProperties properties,
			Matrix4fc transformation) {
		this.tints = tints;
		this.bakedQuads = bakedQuads;
		this.properties = properties;
		this.transformation = transformation;
		this.extents = ItemModelExtents.computePadded(bakedQuads.getAll());

		// 分组：tintindex >= 0 ⇒ 高亮（模型里只有 highlight 加了 tintindex），其余 ⇒ 本体。
		List<BakedQuad> body = new ArrayList<>();
		List<BakedQuad> highlight = new ArrayList<>();
		Identifier atlas = null;
		for (BakedQuad quad : bakedQuads.getAll()) {
			if (quad.materialInfo().isTinted()) {
				highlight.add(quad);
				if (atlas == null) {
					atlas = quad.materialInfo().sprite().atlasLocation();
				}
			} else {
				body.add(quad);
			}
		}
		this.bodyQuads = List.copyOf(body);

		if (highlight.isEmpty()) {
			this.highlightQuads = List.of();
			this.highlightQuadsGui = List.of();
		} else {
			// 高亮那一趟的自发光 RenderType：绑模型自己的图集。
			// 这个物品管线默认开背面剔除 ⇒ 只留翻转立方体的背面 ⇒ 只在本体轮廓外成环（关键观感）。
			RenderType highlightRenderType = NeoForgeRenderTypes.getItemTranslucentUnlit(atlas);
			List<BakedQuad> emissive = new ArrayList<>(highlight.size());
			for (BakedQuad quad : highlight) {
				emissive.add(toEmissive(quad, highlightRenderType));
			}
			this.highlightQuads = List.copyOf(emissive);
			// GUI 版：沿用原 RenderType，只改光照字段。
			List<BakedQuad> gui = new ArrayList<>(highlight.size());
			for (BakedQuad quad : highlight) {
				gui.add(toEmissive(quad, quad.materialInfo().itemRenderType()));
			}
			this.highlightQuadsGui = List.copyOf(gui);
		}
	}

	/**
	 * 把一个高亮四边形换成「自发光」版本：几何、UV、方向、法线、烘焙色全部保持原样，
	 * 只改 {@link BakedQuad.MaterialInfo}：
	 * <ul>
	 *   <li>{@code itemRenderType} → 自发光物品管线（原版提交 draw 时按它选 RenderType）；</li>
	 *   <li>{@code lightEmission} → {@link #HIGHLIGHT_EMISSION}（顶点光照抬到最亮）；</li>
	 *   <li>{@code shade = false} / {@code ambientOcclusion = false} → 不再按朝向压暗。</li>
	 * </ul>
	 * 另外把顶点烘焙色乘上 {@link #HIGHLIGHT_COLOR}（1.0 白 × 1.0 alpha 时是 no-op，保留调色/调透明度旋钮）。
	 */
	private static BakedQuad toEmissive(BakedQuad quad, RenderType highlightRenderType) {
		BakedQuad.MaterialInfo src = quad.materialInfo();
		BakedQuad.MaterialInfo lit = new BakedQuad.MaterialInfo(
				src.sprite(),
				src.layer(),
				highlightRenderType,
				src.tintIndex(),
				false,
				HIGHLIGHT_EMISSION,
				false);
		BakedColors colors = quad.bakedColors();
		BakedColors tinted = BakedColors.of(
				ARGB.multiply(colors.color(0), HIGHLIGHT_COLOR),
				ARGB.multiply(colors.color(1), HIGHLIGHT_COLOR),
				ARGB.multiply(colors.color(2), HIGHLIGHT_COLOR),
				ARGB.multiply(colors.color(3), HIGHLIGHT_COLOR));
		return new BakedQuad(
				quad.position0(),
				quad.position1(),
				quad.position2(),
				quad.position3(),
				quad.packedUV0(),
				quad.packedUV1(),
				quad.packedUV2(),
				quad.packedUV3(),
				quad.direction(),
				lit,
				quad.bakedNormals(),
				tinted);
	}

	@Override
	public void update(ItemStackRenderState output, ItemStack item, ItemModelResolver resolver, ItemDisplayContext displayContext,
			ClientLevel level, ItemOwner owner, int seed) {
		if (DEBUG_LOG_CONTEXTS && LOGGED_CONTEXTS.add(displayContext)) {
			FullFunnyMod.LOGGER.info("[wwl-item] 进入自定义物品模型：displayContext={}（能打出这行 ⇒ items/*.json 用的是 full_funny:whirlwind_launcher_emissive）",
					displayContext);
		}

		// ---- ★ 改装物里有附魔物品 ⇒ 整个物品模型也加附魔光效 ----
		// 与实体形态（WhirlwindLauncherRenderer）保持一致：本体 + 旋风都描上附魔光效。
		// 物品形态没有实体的同步字段，读的是 CUSTOM_DATA 里的 Ammo（取回方块后仍带着改装物）。
		final boolean foil = item.hasFoil() || WhirlwindLauncherEntity.itemHasEnchantedExtra(item,
				level != null ? level.registryAccess() : RegistryAccess.EMPTY);

		output.appendModelIdentityElement(this);
		ItemStackRenderState.LayerRenderState layer = output.newLayer();

		// 原版按 foilType 自己叠附魔光效（本体和高亮两趟都会叠）。
		if (foil) {
			layer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
			output.setAnimated();
			output.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
		}

		// 染色层：本物品没有注册 tint 源，列表为空 ⇒ 顶点色按 -1（白）算，与 1.21.1 一致。
		if (!this.tints.isEmpty()) {
			IntList tintLayers = layer.tintLayers();
			for (ItemTintSource tintSource : this.tints) {
				int tint = tintSource.calculate(item, level, owner == null ? null : owner.asLivingEntity());
				tintLayers.add(tint);
				output.appendModelIdentityElement(tint);
			}
		}

		layer.setExtents(() -> this.extents);
		layer.setLocalTransform(this.transformation);
		this.properties.applyToLayer(layer, displayContext);

		// ★ 两趟仍然按「本体 → 高亮」的顺序排；原版提交时逐面按各自的 RenderType 分批，
		//   RenderType 一变就先 flush 上一批，所以到达 GPU 的顺序一定是本体在前、高亮在后。
		List<BakedQuad> quadList = layer.prepareQuadList();
		quadList.addAll(this.bodyQuads);
		quadList.addAll(displayContext == ItemDisplayContext.GUI ? this.highlightQuadsGui : this.highlightQuads);

		if (this.bakedQuads.hasMaterialFlag(BakedQuad.FLAG_ANIMATED)) {
			output.setAnimated();
		}

		if (DEBUG_LOG_CONTEXTS && !this.highlightQuads.isEmpty() && LOGGED_HIGHLIGHT_CONTEXTS.add(displayContext)) {
			FullFunnyMod.LOGGER.info(
					"[wwl-item] 画高亮发光：displayContext={} | 四边形 {} 个 | 自发光物品管线 | 光照=15/15 | 顶点色=白×贴图 alpha={} | 允许剔除（只留翻转立方体的背面）⇒ 只在本体轮廓外成环",
					displayContext, this.highlightQuads.size(), HIGHLIGHT_ALPHA);
		}
	}

	/** 把 {@code "type": "full_funny:whirlwind_launcher_emissive"} 注册进物品模型类型表。 */
	@SubscribeEvent
	public static void onRegisterItemModels(RegisterItemModelsEvent event) {
		event.register(MODEL_TYPE, Unbaked.MAP_CODEC);
	}

	/**
	 * 物品模型 JSON 的“未烘焙”形态。
	 *
	 * <p>字段刻意与原版 {@code minecraft:model} 完全一致（{@code model} / {@code transformation} / {@code tints}），
	 * 这样把 items JSON 里的 {@code "type"} 从 {@code minecraft:model} 换成本类型即可，
	 * 其余内容一个字都不用改。
	 */
	public record Unbaked(Identifier model, Optional<Transformation> transformation, List<ItemTintSource> tints) implements ItemModel.Unbaked {
		public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(
				i -> i.group(
						Identifier.CODEC.fieldOf("model").forGetter(Unbaked::model),
						Transformation.EXTENDED_CODEC.optionalFieldOf("transformation").forGetter(Unbaked::transformation),
						ItemTintSources.CODEC.listOf().optionalFieldOf("tints", List.of()).forGetter(Unbaked::tints))
						.apply(i, Unbaked::new));

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			resolver.markDependency(this.model);
		}

		@Override
		public ItemModel bake(ItemModel.BakingContext context, Matrix4fc transformation) {
			ModelBaker baker = context.blockModelBaker();
			ResolvedModel resolvedModel = baker.getModel(this.model);
			TextureSlots textureSlots = resolvedModel.getTopTextureSlots();
			QuadCollection quads = resolvedModel.bakeTopGeometry(textureSlots, baker, BlockModelRotation.IDENTITY);
			ModelRenderProperties properties = ModelRenderProperties.fromResolvedModel(baker, resolvedModel, textureSlots);
			Matrix4fc modelTransform = Transformation.compose(transformation, this.transformation);
			return new WhirlwindLauncherItemRenderer(this.tints, quads, properties, modelTransform);
		}

		@Override
		public MapCodec<Unbaked> type() {
			return MAP_CODEC;
		}
	}
}
