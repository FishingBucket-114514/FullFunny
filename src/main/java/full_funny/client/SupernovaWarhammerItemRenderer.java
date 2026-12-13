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
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.TextureSlots;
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

/**
 * 「超新星巨锤」物品的自定义物品模型（MC 26.1.2 的 {@link ItemModel} 路线）。
 *
 * <p><b>目标：让 {@code models/custom/supernovawar_hammer.json} 里所有 {@code "name": "Light"}
 * 的 element（当前模型：33 个 / 198 个面）在开光影（Iris / Oculus / OptiFine）时也发光。</b>
 *
 * <h2>★ 26.1.2 移植说明（与 1.21.1 的 BEWLR 实现的差异）</h2>
 * <p>1.21.1 用的是 NeoForge 的 {@code BlockEntityWithoutLevelRenderer}（BEWLR）：自定义渲染器
 * 自己去拿 {@code BakedModel}、自己遍历 {@code getQuads}、自己开 {@code MultiBufferSource} 画两趟。
 * 26.1.2 里那套 API 整体不存在了（{@code BlockEntityWithoutLevelRenderer}、{@code MultiBufferSource}、
 * {@code RenderType.create(...)} 的 {@code RenderStateShard} 组合式写法、{@code BakedQuad#getVertices}
 * 全部消失）。新的范式是：
 * <ul>
 *   <li>物品模型 JSON（{@code assets/full_funny/items/supernova_warhammer.json}）里写
 *       {@code "model": {"type": "full_funny:supernova_warhammer_emissive", "model": "full_funny:item/supernova_warhammer"}}；</li>
 *   <li>本类就是这个 {@code type} 对应的 {@link ItemModel}：在 {@code bake} 阶段把子模型烘成
 *       {@link QuadCollection}，按 {@code tintindex} 分成「本体 / Light」两组，
 *       并把 Light 那一组的 {@link BakedQuad.MaterialInfo} 换成<b>自发光 RenderType + 顶点光照 15</b>；</li>
 *   <li>{@code update} 阶段把两组四边形按原顺序塞进 {@link ItemStackRenderState.LayerRenderState}，
 *       <b>真正提交 draw call 的是原版 {@code ItemFeatureRenderer}</b> —— 它逐面按
 *       {@code materialInfo().itemRenderType()} 选 RenderType。于是「两趟绘制」仍然成立，只是第二趟的
 *       RenderType 变成了四边形自己的属性，而不是我们手动 {@code getBuffer(...)}。</li>
 * </ul>
 * <p>等价关系（1.21.1 → 26.1.2）：
 * <table border="1">
 *   <caption>逐项对照</caption>
 *   <tr><th>1.21.1</th><th>26.1.2</th></tr>
 *   <tr><td>{@code model.getQuads(null, dir, random)} 逐方向遍历</td><td>烘焙期一次性拿 {@link QuadCollection#getAll()}</td></tr>
 *   <tr><td>{@code quad.isTinted()} 分组</td><td>{@code quad.materialInfo().isTinted()} 分组（{@code tintIndex != -1}）</td></tr>
 *   <tr><td>{@code RenderType.text(TextureAtlas.LOCATION_BLOCKS)}</td><td>{@code RenderTypes.entitySolid(图集)}（不透明，光影友好）（自发光/无方向光照的物品管线）</td></tr>
 *   <tr><td>顶点光照手写 {@code LightTexture.FULL_BRIGHT}</td><td>四边形属性 {@code MaterialInfo#lightEmission = 15} ⇒ 顶点写入时自动抬到 15/15</td></tr>
 *   <tr><td>顶点色手写 {@code setColor(...)}</td><td>顶点烘焙色 {@link BakedColors} × {@link #LIGHT_COLOR}</td></tr>
 *   <tr><td>{@code ItemRenderer#getFoilBufferDirect} 叠附魔光效</td><td>{@code LayerRenderState#setFoilType}，原版自己叠</td></tr>
 *   <tr><td>display 变换由 {@code ItemRenderer} 写进 PoseStack</td><td>由 {@code ModelRenderProperties}（模型 {@code display} 块）在提交时应用</td></tr>
 * </table>
 *
 * <h2>怎么把「Light」和本体分开：{@code tintindex}</h2>
 * <p>原版 JSON 模型没有「自发光 / emissive」这个字段，也没有「按 element 名字设置渲染属性」的接口；
 * 烘焙成 {@link BakedQuad} 之后，element 的名字就丢失了（{@link BakedQuad} 只剩顶点 / UV / 方向 /
 * {@link BakedQuad.MaterialInfo} 这几个字段）。所以这里沿用 {@link WhirlwindLauncherItemRenderer}
 * 已经验证过的那一招：
 * <ul>
 *   <li>在那个模型所有 {@code Light} element 的<b>每个面</b>（当前 33 个 element / 198 个面）上加
 *       {@code "tintindex": 0}；其它 4 个 element 的 24 个面<b>一个都不带</b>；</li>
 *   <li>烘焙后 {@code materialInfo().isTinted()} 就是天然的「这个面属于 Light」标记：
 *       {@code tintindex >= 0} ⇒ Light，{@code -1} ⇒ 本体。</li>
 * </ul>
 * <p><b>为什么不用 sprite / UV 区分：</b>这个模型只有一张贴图
 * {@code full_funny:block/supernovawarhammer}，Light 和本体<b>共用同一张图</b>
 * （只是 UV 区域不同），烘焙后 {@code quad.materialInfo().sprite()} 对所有面完全相同 ⇒ 区分不出来。
 * 要只用 sprite 区分，就得把每个 Light 面逐个改成另一张图（还得再造一份贴图副本），改动更大，
 * 也更容易在 Blockbench 里被覆盖。</p>
 * <p>物品颜色表（{@code ItemColors} / 26.1.2 的 {@code ItemTintSource}）里没有注册本物品，
 * {@code tintindex} 不会被任何染色逻辑吃掉（{@code tintLayers} 为空 ⇒ 顶点色按 -1 白色算）；
 * 而且除了本类，没有别的地方会解释这个 {@code tintindex}。</p>
 *
 * <h2>「自发光」的两道保险（与 1.21.1 完全一致）</h2>
 * <ol>
 *   <li><b>换成不透明实体管线</b>：{@code RenderTypes.entitySolid(...)}（原本是 getItemTranslucentUnlit 的 alpha 混合，光影下会变透明）用的是
 *       {@code neoforge:core/item_unlit} 顶点着色器 —— 不做方向光照（原版 {@code item_translucent}
 *       会按面朝向压暗），颜色 = 贴图 × 顶点色，于是不受世界明暗影响；</li>
 *   <li><b>顶点光照写满</b>：{@code MaterialInfo#lightEmission = 15}，原版写顶点时走
 *       {@code LightCoordsUtil.lightCoordsWithEmission(light, 15)} ⇒ 方块光/天光都抬到 15
 *       （= 1.21.1 手写的 {@code LightTexture.FULL_BRIGHT}）。开光影时即便光影包把这条管线换成自己的
 *       shader、又仍然按 lightmap 采样，采到的也是最亮的那一格。</li>
 * </ol>
 * <p>不需要自定义 shader，也不需要 mixin。与 1.21.1 的差别只有一处：1.21.1 第二趟用的是
 * {@code RenderType.text(...)}（原版文字管线，靠光影包通常不替换它），26.1.2 改用
 * {@code item_unlit} 物品管线（NeoForge 自带的「无方向光照物品」管线，原版自己的岩浆桶就是这么发光的）。
 * 两者都是「开启背面剔除 + 写深度」，观感一致。</p>
 *
 * <h2>维护须知（给以后改模型的人）</h2>
 * <p>{@code tintindex} 是「这个面属于 Light」的唯一标记，写在模型 JSON 的每个 face 上。
 * <b>规则：{@code "name": "Light"} 的 element，它的每个面都必须带 {@code "tintindex": 0}；
 * 其它 element 的面一个都不能带。</b>满足规则的 Light 就会自动发光，不需要改任何 Java 代码。
 *
 * <p>新建/改名 Light element 时，Blockbench 不会替你补这个标记（改名只改名字）。所以
 * {@code mcreator.gradle} 里有一个 {@code markSupernovaLightFaces} 任务：每次 {@code processResources}
 * 之后都会把<b>所有</b> {@code Light} element 的面补上 {@code "tintindex": 0}（只改构建产物，
 * 不动 {@code src} 里的源文件）。也就是说：<b>在 Blockbench 里把 element 改名成 {@code Light}
 * 再导出，构建出来的模组里它就会发光</b>，不会因为漏标记而失效。
 *
 * <p>面数核对：模型当前 37 个 element（33 个 {@code Light} + 4 个本体），
 * Light 面 = 33 × 6 = 198，本体面 = 4 × 6 = 24。26.1.2 里的分组发生在 {@code bake} 阶段
 * （每个物品模型只烘一次）。数字对不上时，先看模型里是不是有 Light element 没被识别
 * （名字拼写、大小写）或者本体 element 被误命名。
 *
 * <h2>坐标系 / display 变换</h2>
 * <p>display 变换（第一/第三人称、掉落物、物品展示框、GUI 图标的位置和朝向）由模型 JSON 的
 * {@code display} 块给出，本类通过 {@link ModelRenderProperties} 原样交给原版，
 * 所以与「没有自定义模型时」完全一致。
 *
 * <p>⚠️ 本类只在物理客户端加载：入口是本类自己的 {@code @EventBusSubscriber(value = Dist.CLIENT)}，
 * 服务端永远不会碰它。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class SupernovaWarhammerItemRenderer implements ItemModel {

	/** 物品模型 JSON 里用的类型名：{@code "type": "full_funny:supernova_warhammer_emissive"}。 */
	public static final Identifier MODEL_TYPE = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "supernova_warhammer_emissive");

	/** 诊断开关：默认关闭（正常游玩不刷日志）。
	 *  排查时改成 {@code true}，每个 display 上下文第一次进来时各打一行日志，看到
	 *  {@code [snw-item] 画 Light 发光} 就说明本模型真的被用上了、Light 那一组四边形也在。 */
	private static final boolean DEBUG_LOG_CONTEXTS = false;

	/** 已经打过「进入自定义物品模型」日志的上下文。 */
	private static final Set<ItemDisplayContext> LOGGED_CONTEXTS = EnumSet.noneOf(ItemDisplayContext.class);

	/** 已经打过「画 Light」日志的上下文。 */
	private static final Set<ItemDisplayContext> LOGGED_LIGHT_CONTEXTS = EnumSet.noneOf(ItemDisplayContext.class);

	/** Light 面用的顶点 RGB（1,1,1 = 交给贴图自己的颜色，不改观感）。 */
	private static final float LIGHT_TINT = 1.0F;

	/** Light 面的不透明度（1.0 = 与贴图 alpha 一致）。 */
	private static final float LIGHT_ALPHA = 1.0F;

	/** Light 面顶点颜色的乘数：等价于 1.21.1 里 {@code setColor(LIGHT_TINT * 255, ..., LIGHT_ALPHA * 255)}。 */
	private static final int LIGHT_COLOR = ((int) (LIGHT_ALPHA * 255.0F) << 24)
			| ((int) (LIGHT_TINT * 255.0F) << 16)
			| ((int) (LIGHT_TINT * 255.0F) << 8)
			| (int) (LIGHT_TINT * 255.0F);

	/** Light 面顶点光照的抬升值：15 = 方块光 15 / 天光 15（原 1.21.1 的 {@code LightTexture.FULL_BRIGHT}）。 */
	private static final int LIGHT_EMISSION = 15;

	/** 本体（非 Light 面）。 */
	private final List<BakedQuad> bodyQuads;

	/** Light 面（已换成不透明的实体 RenderType + 顶点光照 15）。 */
	private final List<BakedQuad> lightQuads;

	/**
	 * Light 面的「GUI 版」：只把顶点光照抬到 15、关掉方向光照，<b>RenderType 沿用原版</b>。
	 *
	 * <p>世界里的自发光管线（{@code RenderTypes.entitySolid}）绑定的是<b>方块图集</b>，
	 * 而 GUI 里的物品图标走的是另一套渲染状态（2D、GUI 图集 + {@code GUI_ITEM} 管线）。
	 * 把世界管线塞进 GUI ⇒ 四边形拿方块图集的 UV 去 GUI 图集里采样，采样不到就是
	 * 那块标志性的<b>紫黑 missing texture</b>（玩家截图：铁砧 / 物品栏里的巨锤图标变成紫黑方块）。
	 * 所以 GUI 上下文必须换回原版自己的 {@code itemRenderType()}，只保留「顶点光照 15」这一项。
	 */
	private final List<BakedQuad> lightQuadsGui;

	/** 模型 {@code tints} 块给出的染色源（本物品没有，保持为空；为与 {@code minecraft:model} 等价而保留）。 */
	private final List<ItemTintSource> tints;

	/** 模型 {@code display} 变换 / 粒子贴图 / gui_light（原样转交给原版）。 */
	private final ModelRenderProperties properties;

	/** 物品模型 JSON 上的 {@code transformation}（与 {@code display} 相乘）。 */
	private final Matrix4fc transformation;

	/** GUI 里算包围盒用。 */
	private final Vector3fc[] extents;

	/** 子模型里所有四边形（本体 + Light），只用来算 extents / 动画面标记。 */
	private final QuadCollection bakedQuads;

	private SupernovaWarhammerItemRenderer(List<ItemTintSource> tints, QuadCollection bakedQuads, ModelRenderProperties properties,
			Matrix4fc transformation) {
		this.tints = tints;
		this.bakedQuads = bakedQuads;
		this.properties = properties;
		this.transformation = transformation;
		this.extents = ItemModelExtents.computePadded(bakedQuads.getAll());

		// 分组：tintindex >= 0 ⇒ Light（模型里只有 Light 加了 tintindex），其余 ⇒ 本体。
		List<BakedQuad> body = new ArrayList<>();
		List<BakedQuad> light = new ArrayList<>();
		Identifier atlas = null;
		for (BakedQuad quad : bakedQuads.getAll()) {
			if (quad.materialInfo().isTinted()) {
				light.add(quad);
				if (atlas == null) {
					atlas = quad.materialInfo().sprite().atlasLocation();
				}
			} else {
				body.add(quad);
			}
		}
		this.bodyQuads = List.copyOf(body);

		if (light.isEmpty()) {
			this.lightQuads = List.of();
			this.lightQuadsGui = List.of();
		} else {
			// Light 那一趟的自发光 RenderType：绑模型自己的图集（巨锤用的是方块图集，UV 就是图集空间坐标）。
			//
			// ★★ 光影兼容（关键）：这里<b>不再</b>用 NeoForgeRenderTypes.getItemTranslucentUnlit。
			//   那条管线是 BlendFunction.TRANSLUCENT（alpha 混合）且带 OutputTarget.ITEM_ENTITY_TARGET；
			//   光影包（Iris）接管 minecraft: 管线后，巨锤的 Light 面在 gbuffers_hand /
			//   gbuffers_entities 里按 alpha 混合写进 gbuffer 的 albedo.a，composite 再把它们
			//   当半透明几何处理 ⇒ 观感就是「发光部分变得透明」。
			//   世界侧改成<b>不透明</b> RenderType：Light 面 = 贴图原色 + 顶点光照 15（不吃方向光），
			//   实心显示，光影只当作普通实体几何处理。
			//   GUI 图标走 update() 里的 GUI 分支（沿用原版 RenderType），不受影响。
			RenderType lightRenderType = atlas == null ? null : RenderTypes.entitySolid(atlas);
			List<BakedQuad> emissive = new ArrayList<>(light.size());
			for (BakedQuad quad : light) {
				emissive.add(toEmissive(quad, lightRenderType));
			}
			this.lightQuads = List.copyOf(emissive);
			// GUI 版：沿用原 RenderType，只改光照字段（否则 GUI 里会是紫黑 missing texture）。
			List<BakedQuad> gui = new ArrayList<>(light.size());
			for (BakedQuad quad : light) {
				gui.add(toEmissive(quad, quad.materialInfo().itemRenderType()));
			}
			this.lightQuadsGui = List.copyOf(gui);
		}
	}

	/**
	 * 把一个 Light 四边形换成「自发光」版本：几何、UV、方向、法线、烘焙色全部保持原样，
	 * 只改 {@link BakedQuad.MaterialInfo}：
	 * <ul>
	 *   <li>{@code itemRenderType} → 自发光管线（原版提交 draw 时按它选 RenderType）；
	 *       GUI 版直接传原四边形的 {@code itemRenderType()}（即沿用原版）。</li>
	 *   <li>{@code lightEmission} → {@link #LIGHT_EMISSION}（顶点光照抬到最亮）；</li>
	 *   <li>{@code shade = false} / {@code ambientOcclusion = false} → 不再按朝向压暗（自发光面不该有方向光照）。</li>
	 * </ul>
	 * 另外把顶点烘焙色乘上 {@link #LIGHT_COLOR}（1.0 白 × 1.0 alpha 时是 no-op，保留原来的调色/调透明度旋钮）。
	 */
	private static BakedQuad toEmissive(BakedQuad quad, RenderType lightRenderType) {
		BakedQuad.MaterialInfo src = quad.materialInfo();
		BakedQuad.MaterialInfo lit = new BakedQuad.MaterialInfo(
				src.sprite(),
				src.layer(),
				lightRenderType,
				src.tintIndex(),
				false,
				LIGHT_EMISSION,
				false);
		BakedColors colors = quad.bakedColors();
		BakedColors tinted = BakedColors.of(
				ARGB.multiply(colors.color(0), LIGHT_COLOR),
				ARGB.multiply(colors.color(1), LIGHT_COLOR),
				ARGB.multiply(colors.color(2), LIGHT_COLOR),
				ARGB.multiply(colors.color(3), LIGHT_COLOR));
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
			FullFunnyMod.LOGGER.info("[snw-item] 进入自定义物品模型：displayContext={}（能打出这行 ⇒ items/*.json 用的是 full_funny:supernova_warhammer_emissive）",
					displayContext);
		}

		output.appendModelIdentityElement(this);
		ItemStackRenderState.LayerRenderState layer = output.newLayer();

		// 附魔光效：与原版一致，本体和 Light 两趟都叠 glint（原版按 foilType 自己叠）。
		if (item.hasFoil()) {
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

		// ★ 两趟仍然按「本体 → Light」的顺序排；原版提交时逐面按各自的 RenderType 分批，
		//   RenderType 一变就先 flush 上一批，所以到达 GPU 的顺序一定是本体在前、Light 在后。
		//   Light 面统一用不透明的实体 RenderType：GUI 的 3D 预览（GuiItemAtlas.drawToSlot）
		//   和世界里走的是同一套提交流程，所以这里不再区分显示上下文。
		List<BakedQuad> quadList = layer.prepareQuadList();
		quadList.addAll(this.bodyQuads);
		// ★ GUI（物品栏 / 铁砧 / tooltip 图标）用「原版 RenderType + 顶点光照 15」那一组：
		//   世界自发光管线绑的是方块图集，在 GUI 2D 状态里采样不到 ⇒ 紫黑 missing texture。
		quadList.addAll(displayContext == ItemDisplayContext.GUI ? this.lightQuadsGui : this.lightQuads);

		if (this.bakedQuads.hasMaterialFlag(BakedQuad.FLAG_ANIMATED)) {
			output.setAnimated();
		}

		if (DEBUG_LOG_CONTEXTS && !this.lightQuads.isEmpty() && LOGGED_LIGHT_CONTEXTS.add(displayContext)) {
			FullFunnyMod.LOGGER.info(
					"[snw-item] 画 Light：displayContext={} | 四边形 {} 个 | 自发光物品管线 | 顶点光照=15/15 | 顶点色=白×贴图 alpha={}",
					displayContext, this.lightQuads.size(), LIGHT_ALPHA);
		}
	}

	/** 把 {@code "type": "full_funny:supernova_warhammer_emissive"} 注册进物品模型类型表。 */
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
			return new SupernovaWarhammerItemRenderer(this.tints, quads, properties, modelTransform);
		}

		@Override
		public MapCodec<Unbaked> type() {
			return MAP_CODEC;
		}
	}
}
