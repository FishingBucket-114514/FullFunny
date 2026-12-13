package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.ThrownItemRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemDisplayContext;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

import full_funny.FullFunnyMod;
import full_funny.entity.ThrowingDiscEntity;
import full_funny.init.FullFunnyModEntities;

/**
 * 「飞盘」的渲染器。
 *
 * <p>飞盘的模型就是物品自身的 16×16 贴图（每种材质一张），所以这里用原版
 * {@link ItemModelResolver} 把 {@link ThrowingDiscEntity#getDiscStack()} 解析成
 * {@link ThrownItemRenderState}，再自己摆姿态：
 * <ol>
 *   <li>用 {@link ItemDisplayContext#NONE} 上下文 —— 它没有 {@code display} 变换，
 *       原版会套用 <b>NO_TRANSFORM</b>（{@code translate(-0.5, -0.5, -0.5)}），
 *       于是 16×16 的贴图正好<b>以原点为中心</b>、占 1×1 格。用 {@code GROUND} 会额外
 *       带上 {@code translation [0,2,0] / scale 0.5}，贴图不但变成半格，还会被推离中心
 *       半个格子（自转时就绕着一个偏心的圆心画圈），所以这里刻意不用 GROUND。</li>
 *   <li>绕 X 轴 −90°，把原本竖直的贴图<b>放平</b>成水平圆盘（+Z 法线转向 +Y，正面朝上）；</li>
 *   <li>绕世界 Y 轴按 {@code age × 22.5°/刻} 自转（飞盘在飞行中旋转）；</li>
 *   <li>再叠一点绕 Z 轴的正弦倾斜（±7°），看起来像在空气里轻微摆动；</li>
 *   <li>整体缩放 0.9 → 直径 0.9 格；另抬高 0.125 格，让圆盘位于实体 0.5×0.25 碰撞箱的中央，
 *       撞地反弹时不会有一半陷进方块里。</li>
 * </ol>
 *
 * <p>26.1.2 的渲染是「先抽状态、后提交」：实体数据只能在
 * {@link #extractRenderState} 里读，{@link #submit} 只允许读状态对象。
 * 所以贴图解析放在抽取阶段，描边色 / 光照坐标直接用状态里的值，
 * 自定义管线一概不碰 —— 这样 Iris / Sodium 的光影接管不会受影响。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class ThrowingDiscRenderer extends EntityRenderer<ThrowingDiscEntity, ThrowingDiscRenderer.DiscRenderState> {

	/** 自转速度（度 / 刻）。22.5° × 16 = 一圈。 */
	private static final float SPIN_DEGREES_PER_TICK = 22.5F;

	/** 摆动幅度（度）。 */
	private static final float WOBBLE_DEGREES = 7.0F;

	/** 摆动频率（弧度 / 刻）。 */
	private static final float WOBBLE_RADIANS_PER_TICK = 0.35F;

	/** 整体缩放：NONE 上下文下贴图正好 1 格，0.9 → 直径 0.9 格。 */
	private static final float DISC_SCALE = 0.9F;

	/** 圆盘相对实体原点（碰撞箱底面中心）抬高的高度，让它在 0.5×0.25 碰撞箱里居中。 */
	private static final float CENTER_LIFT = 0.125F;

	private final ItemModelResolver itemModelResolver;

	public ThrowingDiscRenderer(EntityRendererProvider.Context context) {
		super(context);
		this.itemModelResolver = context.getItemModelResolver();
		this.shadowRadius = 0.3F;
	}

	@SubscribeEvent
	public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
		event.registerEntityRenderer(FullFunnyModEntities.THROWING_DISC.get(), ThrowingDiscRenderer::new);
		event.registerEntityRenderer(FullFunnyModEntities.ORBITING_DISC.get(), OrbitingDiscRenderer::new);
	}

	@Override
	public DiscRenderState createRenderState() {
		return new DiscRenderState();
	}

	@Override
	public void extractRenderState(ThrowingDiscEntity entity, DiscRenderState state, float partialTick) {
		super.extractRenderState(entity, state, partialTick);
		this.itemModelResolver.updateForNonLiving(state.item, entity.getDiscStack(),
				ItemDisplayContext.NONE, entity);
		state.spinTicks = entity.tickCount + partialTick;
		state.collectTicks = entity.getCollectTicks();
		// ★ 玩家要求：末影飞盘<b>不出现飞行中的飞盘实体</b> —— 它的「飞行」完全由
		//   模拟轨迹上的末影珍珠粒子表现（见 ThrowingDiscEntity#enderInstantFlight）。
		state.hidden = full_funny.util.EnderDiscTraits.isEnderDisc(entity.getDiscStack());
	}

	@Override
	public void submit(DiscRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector,
			CameraRenderState camera) {
		if (state.hidden) {
			// 末影盘：整枚不画（连回收动画也不画），只留粒子。
			return;
		}
		poseStack.pushPose();

		// ★ 回收动画：剩余刻数越少 ⇒ 飞盘越小、转得越快，看起来像被「吸」进玩家手里。
		float collectProgress = state.collectTicks > 0
				? Mth.clamp(state.collectTicks / (float) ThrowingDiscEntity.COLLECT_ANIMATION_TICKS, 0.0F, 1.0F)
				: 1.0F;
		float discScale = DISC_SCALE * (0.12F + 0.88F * collectProgress);
		float collectSpin = (1.0F - collectProgress) * 540.0F;

		float wobble = Mth.sin(state.spinTicks * WOBBLE_RADIANS_PER_TICK) * WOBBLE_DEGREES;
		// 作用顺序（PoseStack 后写的先作用）：先抬到碰撞箱中央，再放平、自转，最后整体倾斜
		poseStack.translate(0.0F, CENTER_LIFT, 0.0F);
		poseStack.mulPose(Axis.ZP.rotationDegrees(wobble));
		poseStack.mulPose(Axis.YP.rotationDegrees(state.spinTicks * SPIN_DEGREES_PER_TICK + collectSpin));
		poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
		poseStack.scale(discScale, discScale, discScale);

		state.item.submit(poseStack, submitNodeCollector, state.lightCoords, OverlayTexture.NO_OVERLAY,
				state.outlineColor);

		poseStack.popPose();

		super.submit(state, poseStack, submitNodeCollector, camera);
	}

	/** 飞盘的渲染状态：物品模型 + 自转相位 + 回收动画剩余刻数。 */
	public static class DiscRenderState extends ThrownItemRenderState {
		private float spinTicks;
		private int collectTicks;
		/** 末影飞盘：整枚不渲染（玩家要求「不出现飞行中的末影飞盘实体」）。 */
		private boolean hidden;
	}
}
