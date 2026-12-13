package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.animal.wolf.WolfModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.WolfRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;

import net.minecraft.util.context.ContextKey;

import full_funny.FullFunnyMod;
import full_funny.item.ThrowingDiscItem;

/**
 * <b>把狼叼在嘴里的飞盘画出来</b>（玩家要求：「叼到嘴里面」）。
 *
 * <p>为什么需要单独一层：狼在原生渲染里没有「手持物品层」（只有玩家 / 骷髅那类人形才有），
 * 所以主手槽里那枚盘默认是<b>看不见</b>的。这里给 {@code WolfRenderer} 加一层，
 * 把盘画在头部模型的前下方（嘴的位置）。
 *
 * <p>物品数据怎么拿到渲染层：26.1.2 的渲染是「抽状态 → 提交」两段式，
 * 渲染层只能读 {@code WolfRenderState}。所以用 NeoForge 的
 * {@link RegisterRenderStateModifiersEvent} 在抽取阶段把主手物品解析成
 * {@link ItemStackRenderState}，塞进 render state 的扩展数据里，渲染层再取出来提交。
 */
public class WolfMouthDiscLayer extends RenderLayer<WolfRenderState, WolfModel> {

	/** 渲染状态里存放「嘴里那枚飞盘模型」的键。 */
	private static final ContextKey<ItemStackRenderState> MOUTH_DISC_KEY =
			new ContextKey<>(net.minecraft.resources.Identifier.fromNamespaceAndPath(
					FullFunnyMod.MODID, "wolf_mouth_disc"));

	/**
	 * 盘相对「头部枢轴」的偏移（格）。
	 *
	 * <p>按 {@code AdultWolfModel} 的真实几何算：{@code head} 枢轴在 {@code (-1, 13.5, -7)} 像素，
	 * 吻部（鼻子 cube）在 z = -5~-1 像素、y = 0~3 像素（模型内 y 向下），
	 * 而吻部中线在 x = 0 —— 相对枢轴是 <b>+1 像素（0.0625 格）</b>，不是 -1。
	 */
	private static final float MOUTH_FORWARD = 0.38F;

	/** 往下：鼻子中线是 0.10 格，按玩家截图逐次微调（0.14 → 0.18）。 */
	private static final float MOUTH_DOWN = 0.18F;

	/** 往右：枢轴在 x = -1 像素，按截图反馈逐次右移（0.02 → 0.05）。 */
	private static final float MOUTH_SIDE = 0.05F;

	/** 盘的大小：整张 16×16 贴图在 NONE 上下文下是 1 格，缩到约 0.36 格宽（比狼头略小）。 */
	private static final float DISC_SCALE = 0.36F;

	public WolfMouthDiscLayer(RenderLayerParent<WolfRenderState, WolfModel> parent) {
		super(parent);
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
			WolfRenderState state, float yRot, float xRot) {
		ItemStackRenderState disc = state.getRenderData(MOUTH_DISC_KEY);
		if (disc == null || disc.isEmpty()) {
			return;
		}
		ModelPart head = this.getParentModel().root().getChild("head");

		poseStack.pushPose();
		// 先把坐标系挪到头部（含头部自身的俯仰 / 摇头），再往前下方推到嘴。
		head.translateAndRotate(poseStack);
		poseStack.translate(MOUTH_SIDE, MOUTH_DOWN, -MOUTH_FORWARD);
		// 盘原本是竖直的一张图：放平成水平圆盘，看起来像被叼住。
		poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
		poseStack.scale(DISC_SCALE, DISC_SCALE, DISC_SCALE);
		disc.submit(poseStack, collector, lightCoords, OverlayTexture.NO_OVERLAY, 0);
		poseStack.popPose();
	}

	/**
	 * 注册渲染状态修饰器 + 给狼渲染器加层。
	 *
	 * <p>两个事件都在 mod 总线（{@code RegisterRenderStateModifiersEvent} 是 FML 事件）。
	 */
	@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
	public static final class Registration {

		private Registration() {
		}

		/** 抽取阶段：把主手那枚飞盘解析成可直接提交的物品模型状态。 */
		@SubscribeEvent
		public static void registerRenderStateModifiers(RegisterRenderStateModifiersEvent event) {
			event.registerEntityModifier(net.minecraft.client.renderer.entity.WolfRenderer.class,
					(wolf, state) -> {
						ItemStack stack = wolf.getMainHandItem();
						if (!(stack.getItem() instanceof ThrowingDiscItem)) {
							state.setRenderData(MOUTH_DISC_KEY, null);
							return;
						}
						// ★ 玩家要求「飞盘跟随时嘴里也要能看到盘」：
						//   忠诚盘被叼进嘴里后会立刻转成环绕形态，但主手那份「母盘」仍在
						//   （{@code orbit_deployed} 组件只是标记），所以照常画出来 ——
						//   以前这里遇到 isDeployed 就置空，看起来像「盘凭空消失了」。
						ItemStackRenderState item = new ItemStackRenderState();
						ItemModelResolver resolver = Minecraft.getInstance().getItemModelResolver();
						resolver.updateForNonLiving(item, stack, ItemDisplayContext.NONE, wolf);
						state.setRenderData(MOUTH_DISC_KEY, item);
					});
		}

		/** 给原版狼渲染器挂上嘴部飞盘层。 */
		@SubscribeEvent
		public static void addLayers(EntityRenderersEvent.AddLayers event) {
			net.minecraft.client.renderer.entity.WolfRenderer renderer =
					event.getRenderer(net.minecraft.world.entity.EntityType.WOLF);
			if (renderer != null) {
				renderer.addLayer(new WolfMouthDiscLayer(renderer));
			}
		}
	}
}
