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
 * 「星界铁砧」<b>物品形态</b>的自定义物品模型（把 {@code models/custom/galactic_anvil_0.json} 里
 * 4 个 {@code "name": "Light"} 的 element 画成自发光），结构与
 * {@link SupernovaWarhammerItemRenderer} / {@link WhirlwindLauncherItemRenderer} 完全一致，
 * 只是换了模型、模型类型名与日志前缀。
 *
 * <h2>26.1.2：BEWLR 没了，改成「自定义物品模型类型」</h2>
 * <p>1.21.1 的做法是 {@code BlockEntityWithoutLevelRenderer} +
 * {@code IClientItemExtensions#getCustomRenderer()} + 烘焙模型上的 {@code isCustomRenderer()} 旗子。
 * 26.1.2 <b>三者全部删除</b>（{@code ItemRenderer}、{@code BakedModel}、
 * {@code BlockEntityWithoutLevelRenderer} 都不存在了），物品渲染变成
 * 「数据驱动的 {@code ItemModel} → {@link ItemStackRenderState} → 延迟提交」。
 * 所以这里改成实现 {@link ItemModel}（+ 一个 {@code Unbaked} 记录），
 * 通过 NeoForge 的 {@link RegisterItemModelsEvent} 注册成新的模型类型
 * {@code full_funny:galactic_anvil_emissive}。
 *
 * <p>要让它在游戏里生效，物品模型 JSON（{@code assets/full_funny/items/galactic_anvil.json}，
 * 1.21.4+ 的新格式）的 {@code "type"} 必须写成 {@code full_funny:galactic_anvil_emissive}，
 * 其余字段与 {@code minecraft:model} 完全一致：
 * <pre>{@code
 * {
 *   "model": {
 *     "type": "full_funny:galactic_anvil_emissive",
 *     "model": "full_funny:item/galactic_anvil"
 *   }
 * }
 * }</pre>
 *
 * <h2>为什么方块形态不用这里管</h2>
 * <p>铁砧方块本身已经开了 NeoForge 的
 * {@code BlockBehaviour.Properties#emissiveRendering(...) -> true}（见 {@code GalacticAnvilBlock}），
 * 方块在<b>世界里</b>的所有面本来就全亮。所以本类只负责<b>物品形态</b>：
 * 手持（第一/第三人称）、掉落物、物品展示框、GUI —— 这些路径走的是物品模型，
 * 不受方块属性影响。
 *
 * <h2>怎么把 Light 和本体分开：{@code tintindex}</h2>
 * <p>这个模型有 8 个 element：4 个本体（{@code Top / Button / Body1 / Body2}，24 个面）和
 * 4 个 {@code Light}（每个都比对应本体大 0.5 格，是包在<b>外面</b>的一层壳，也共 24 个面）。
 * 因为 element 名字烘焙后就丢了（{@link BakedQuad} 只有顶点 / tintIndex / direction / sprite），
 * 所以沿用锤子那套标记法：
 * <ul>
 *   <li>4 个 {@code Light} element 的<b>每个面</b>都带 {@code "tintindex": 0}；4 个本体一个都不带；</li>
 *   <li>烘焙后 {@code materialInfo().isTinted()}（{@code tintIndex != -1}）
 *       就是天然的「这面属于 Light」标记。</li>
 * </ul>
 * <p>模型只有一张贴图（{@code full_funny:block/galactic_anvil}，Light 壳和本体共用、UV 也相同），
 * 烘焙后 {@code materialInfo().sprite()} 对 48 个面完全一样 ⇒ 只能靠 tintindex 区分。
 *
 * <h2>「自发光」的两道保险（与 1.21.1 一致）</h2>
 * <ol>
 *   <li><b>换成自发光管线</b>：{@code NeoForgeRenderTypes.getItemTranslucentUnlit(...)} 用的是
 *       {@code neoforge:core/item_unlit} 顶点着色器 —— 不做方向光照，颜色 = 贴图 × 顶点色，
 *       于是不受世界明暗影响；</li>
 *   <li><b>顶点光照写满</b>：{@code MaterialInfo#lightEmission = 15}，写顶点时光照抬到最亮
 *       （等价于 1.21.1 手写的 {@code LightTexture.FULL_BRIGHT}）；开光影时即便光影包把这条管线
 *       换成自己的 shader、又仍然按 lightmap 采样，采到的也是最亮的那一格。</li>
 * </ol>
 * <p>与 1.21.1 的差别只有一处：1.21.1 第二趟用的是
 * {@code RenderType.text(TextureAtlas.LOCATION_BLOCKS)}（原版文字管线），26.1.2 改用
 * {@code item_unlit} 物品管线（NeoForge 自带的「无方向光照物品」管线）。
 *
 * <h2>维护须知（给以后改模型的人）</h2>
 * <p>{@code tintindex} 是「这个面属于 Light」的唯一标记。规则：
 * {@code "name": "Light"} 的 element，它的每个面都必须带 {@code "tintindex": 0}；
 * 其它 element 的面一个都不能带。构建时由 {@code mcreator.gradle} 的
 * {@code markSupernovaLightFaces} 任务自动补齐（只改构建产物，不动 {@code src}）。
 *
 * <p>面数核对：Light 面应当正好 4 × 6 = 24，本体面 4 × 6 = 24。数字对不上时，
 * 先看模型里是不是有 Light element 没被识别（名字拼写、大小写）。
 *
 * <p>⚠️ 本类只在物理客户端加载：入口是本类自己的
 * {@code @EventBusSubscriber(value = Dist.CLIENT)}，服务端永远不会碰它。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class GalacticAnvilItemRenderer implements ItemModel {

	/** 物品模型 JSON 里用的类型名：{@code "type": "full_funny:galactic_anvil_emissive"}。 */
	public static final Identifier MODEL_TYPE = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "galactic_anvil_emissive");

	/** 诊断开关：默认关闭（正常游玩不刷日志）。排查时改成 {@code true}，每个 display 上下文各打一行。 */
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

	/** Light 面（已换成自发光 RenderType + 顶点光照 15）。 */
	private final List<BakedQuad> lightQuads;

	/**
	 * Light 面的「GUI 版」：只把顶点光照抬到 15、关掉方向光照，<b>RenderType 沿用原版</b>。
	 *
	 * <p>自发光 RenderType 带 {@code OutputTarget.ITEM_ENTITY_TARGET}（世界 3D 目标），
	 * 在 GUI（2D 渲染状态）里不会被合成，物品会看起来缺一块。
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

	/** 子模型里所有四边形（本体 + Light），只用来标记「是否含动画贴图」。 */
	private final QuadCollection bakedQuads;

	private GalacticAnvilItemRenderer(List<ItemTintSource> tints, QuadCollection bakedQuads, ModelRenderProperties properties,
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
			// Light 那一趟的自发光 RenderType：绑模型自己的图集（铁砧用的是方块图集，UV 已是图集空间坐标）。
			RenderType lightRenderType = NeoForgeRenderTypes.getItemTranslucentUnlit(atlas);
			List<BakedQuad> emissive = new ArrayList<>(light.size());
			for (BakedQuad quad : light) {
				emissive.add(toEmissive(quad, lightRenderType));
			}
			this.lightQuads = List.copyOf(emissive);
			// GUI 版：沿用原 RenderType，只改光照字段。
			List<BakedQuad> gui = new ArrayList<>(light.size());
			for (BakedQuad quad : light) {
				gui.add(toEmissive(quad, quad.materialInfo().itemRenderType()));
			}
			this.lightQuadsGui = List.copyOf(gui);
		}

		if (this.lightQuads.isEmpty()) {
			FullFunnyMod.LOGGER.warn("[gan-item] 烘焙模型里没有任何 tintindex 标记（本体面 {} 个）⇒ Light 不会发光；"
					+ "多半是 models/custom/galactic_anvil_0.json 被重新导出、tintindex 丢了", this.bodyQuads.size());
		} else {
			FullFunnyMod.LOGGER.info("[gan-item] 面数自检：Light（tintindex>=0，自发光）{} 个 / 本体 {} 个",
					this.lightQuads.size(), this.bodyQuads.size());
		}
	}

	/**
	 * 把一个 Light 四边形换成「自发光」版本：几何、UV、方向、法线全部保持原样，
	 * 只改 {@link BakedQuad.MaterialInfo}：
	 * <ul>
	 *   <li>{@code itemRenderType} → 自发光管线（原版提交 draw 时按它选 RenderType）；</li>
	 *   <li>{@code lightEmission} → {@link #LIGHT_EMISSION}（顶点光照抬到最亮）；</li>
	 *   <li>{@code shade = false} / {@code ambientOcclusion = false} → 不再按朝向压暗。</li>
	 * </ul>
	 * 另外把顶点烘焙色乘上 {@link #LIGHT_COLOR}（1.0 白 × 1.0 alpha 时是 no-op，保留调色旋钮）。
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
			FullFunnyMod.LOGGER.info(
					"[gan-item] 进入自定义物品模型：displayContext={}（能打出这行 ⇒ items/galactic_anvil.json 用的是 full_funny:galactic_anvil_emissive）",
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
		List<BakedQuad> quadList = layer.prepareQuadList();
		quadList.addAll(this.bodyQuads);
		quadList.addAll(displayContext == ItemDisplayContext.GUI ? this.lightQuadsGui : this.lightQuads);

		if (this.bakedQuads.hasMaterialFlag(BakedQuad.FLAG_ANIMATED)) {
			output.setAnimated();
		}

		if (DEBUG_LOG_CONTEXTS && !this.lightQuads.isEmpty() && LOGGED_LIGHT_CONTEXTS.add(displayContext)) {
			FullFunnyMod.LOGGER.info(
					"[gan-item] 画 Light：displayContext={} | 四边形 {} 个 | 自发光物品管线 | 顶点光照=15/15 | 顶点色=白×贴图 alpha={}",
					displayContext, this.lightQuads.size(), LIGHT_ALPHA);
		}
	}

	/** 把 {@code "type": "full_funny:galactic_anvil_emissive"} 注册进物品模型类型表。 */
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
			return new GalacticAnvilItemRenderer(this.tints, quads, properties, modelTransform);
		}

		@Override
		public MapCodec<Unbaked> type() {
			return MAP_CODEC;
		}
	}
}
