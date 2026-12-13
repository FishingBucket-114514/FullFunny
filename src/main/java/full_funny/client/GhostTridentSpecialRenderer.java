package full_funny.client;

import java.util.function.Consumer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.MapCodec;

import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.object.projectile.TridentModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.NoDataSpecialModelRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.resources.Identifier;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterSpecialModelRendererEvent;

import org.joml.Vector3fc;

import full_funny.FullFunnyMod;

/**
 * <b>跟随形态的三叉戟「手持模型」</b>：黑白色调、半透明的原版三叉戟 3D 模型。
 *
 * <p>玩家要求：三叉戟还在背包里、处于环绕形态时，拿在手上的样子要变成
 * 「黑白色调且半透明的三叉戟」，物品栏图标换成 {@code full_funny:item/empty_trident}。
 * 原版 {@code minecraft:trident} 物品模型是写死的 {@code entitySolid} 管线，没法从 JSON
 * 改成半透明，所以这里注册一个自己的 special model 类型：
 * <ul>
 *   <li>贴图 {@code full_funny:textures/entity/trident_ghost.png} —— 原版三叉戟贴图去色后的
 *       黑白版本，像素 alpha 已烘焙成 ~78%；</li>
 *   <li>渲染类型 {@link RenderTypes#entityTranslucent} —— 真正走半透明混合，不再是
 *       实心不透明模型，也不会像 emissive 那样被光影泛光烧成纯白；</li>
 *   <li>物品模型 JSON 里用 {@code {"type": "full_funny:ghost_trident"}} 引用它。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public final class GhostTridentSpecialRenderer implements NoDataSpecialModelRenderer {

	/** 物品模型 JSON 里的类型名：{@code "type": "full_funny:ghost_trident"}。 */
	public static final Identifier MODEL_TYPE =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "ghost_trident");

	/** 黑白半透明贴图（由原版三叉戟贴图去色生成，见 tools/DesaturateTrident.java）。 */
	public static final Identifier TEXTURE =
			Identifier.fromNamespaceAndPath(FullFunnyMod.MODID, "textures/entity/trident_ghost.png");

	/** 半透明实体管线：会按贴图 alpha 混合，且不强制全亮。 */
	private static final RenderType RENDER_TYPE = RenderTypes.entityTranslucent(TEXTURE);

	private final TridentModel model;

	private GhostTridentSpecialRenderer(TridentModel model) {
		this.model = model;
	}

	@SubscribeEvent
	public static void registerSpecialModelRenderers(RegisterSpecialModelRendererEvent event) {
		event.register(MODEL_TYPE, Unbaked.MAP_CODEC);
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords, int overlayCoords,
			boolean hasFoil, int outlineColor) {
		collector.submitModelPart(this.model.root(), poseStack, RENDER_TYPE, lightCoords, overlayCoords,
				null, false, hasFoil, -1, null, outlineColor);
	}

	@Override
	public void getExtents(Consumer<Vector3fc> output) {
		PoseStack poseStack = new PoseStack();
		this.model.root().getExtentsForGui(poseStack, output);
	}

	/** 无参数（{@code "model": {"type": "full_funny:ghost_trident"}}）。 */
	public record Unbaked() implements NoDataSpecialModelRenderer.Unbaked {
		public static final MapCodec<Unbaked> MAP_CODEC = MapCodec.unit(new Unbaked());

		@Override
		public MapCodec<? extends NoDataSpecialModelRenderer.Unbaked> type() {
			return MAP_CODEC;
		}

		@Override
		public NoDataSpecialModelRenderer bake(SpecialModelRenderer.BakingContext context) {
			return new GhostTridentSpecialRenderer(
					new TridentModel(context.entityModelSet().bakeLayer(ModelLayers.TRIDENT)));
		}
	}
}
