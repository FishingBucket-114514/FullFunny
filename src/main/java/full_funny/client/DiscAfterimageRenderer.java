package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.ThrownItemRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

import full_funny.FullFunnyMod;
import full_funny.entity.DiscAfterimageEntity;

/**
 * <b>末影飞盘碰撞点残影的渲染器</b>。
 *
 * <p>★ 玩家要求：<b>「残影要和跟随飞盘一样的残影」</b>。所以这里不再画物品模型
 * （那样是实心的、像真的把一枚盘贴在墙上），而是调用
 * {@link OrbitingDiscRenderer#submitGhostQuad} —— 和跟随盘拖尾<b>同一份实现</b>：
 * 半透明的本体贴图 quad（3 层做厚度）+ 一圈稍大的紫色 quad 垫底当轮廓，
 * 浓度随剩余寿命线性淡出，5 刻（0.25 秒）内消失干净。
 *
 * <p>姿态完全照抄跟随盘：同样的放平（绕 X −90°）、自转（22.5°/刻）、摆动（±7°），
 * 自转相位由实体同步过来的 {@code spinSeed} 决定 —— 也就是「撞上去那一瞬间」的朝向，
 * 这就是玩家要的「对应状态」。
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID, value = Dist.CLIENT)
public class DiscAfterimageRenderer
		extends EntityRenderer<DiscAfterimageEntity, DiscAfterimageRenderer.State> {

	/** 自转速度（度 / 刻），与真实飞盘 / 跟随盘一致。 */
	private static final float SPIN_DEGREES_PER_TICK = 22.5F;

	/** 摆动幅度 / 频率，与真实飞盘 / 跟随盘一致。 */
	private static final float WOBBLE_DEGREES = 7.0F;
	private static final float WOBBLE_RADIANS_PER_TICK = 0.35F;

	/** 直径（格）：和跟随盘残影贴着本体那份一样大。 */
	private static final float DISC_SCALE = 0.9F;

	private final ItemModelResolver itemModelResolver;

	public DiscAfterimageRenderer(EntityRendererProvider.Context context) {
		super(context);
		this.itemModelResolver = context.getItemModelResolver();
		// 残影不留影子，否则贴墙命中时会在地上多出一个黑影。
		this.shadowRadius = 0.0F;
	}

	@SubscribeEvent
	public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
		event.registerEntityRenderer(full_funny.init.FullFunnyModEntities.DISC_AFTERIMAGE.get(),
				DiscAfterimageRenderer::new);
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(DiscAfterimageEntity entity, State state, float partialTick) {
		super.extractRenderState(entity, state, partialTick);
		ItemStack disc = entity.getDisc();
		// 物品模型只为拿「半宽半高」和「贴图」—— 残影本身走 quad，不画这个模型。
		this.itemModelResolver.updateForNonLiving(state.item, disc, ItemDisplayContext.NONE, entity);
		state.texture = OrbitingDiscRenderer.spriteTexture(disc);
		state.ghostBox = state.item.getModelBoundingBox();
		state.spinTicks = entity.getSpinSeed() + entity.tickCount + partialTick;
		// 剩余寿命比例：1 = 刚生成，0 = 即将消失。
		float age = entity.tickCount + partialTick;
		state.fade = Mth.clamp(1.0F - age / (float) DiscAfterimageEntity.LIFE_TICKS, 0.0F, 1.0F);
	}

	@Override
	public void submit(State state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector,
			CameraRenderState camera) {
		if (state.item.isEmpty()) {
			return;
		}
		// 轮廓色与跟随盘同一个紫（{@code OrbitTrailClient.ORBIT_OUTLINE_COLOR}）。
		int color = OrbitTrailClient.ORBIT_OUTLINE_COLOR;
		float outlineR = ((color >> 16) & 0xFF) / 255.0F;
		float outlineG = ((color >> 8) & 0xFF) / 255.0F;
		float outlineB = (color & 0xFF) / 255.0F;

		float wobble = Mth.sin(state.spinTicks * WOBBLE_RADIANS_PER_TICK) * WOBBLE_DEGREES;
		float spin = state.spinTicks * SPIN_DEGREES_PER_TICK;
		// ★ 淡出：从「跟随盘贴着本体那份」的浓度线性收到 0，5 刻内消失干净。
		float alpha = OrbitingDiscRenderer.GHOST_ALPHA_NEWEST * state.fade;

		OrbitingDiscRenderer.submitGhostQuad(poseStack, submitNodeCollector,
				OrbitingDiscRenderer.ghostType(state.texture), Vec3.ZERO,
				OrbitingDiscRenderer.halfExtents(state.ghostBox),
				wobble, spin, DISC_SCALE, alpha, outlineR, outlineG, outlineB);

		super.submit(state, poseStack, submitNodeCollector, camera);
	}

	/** 渲染状态：物品模型（只为取包围盒 / 贴图）+ 自转相位 + 剩余寿命比例。 */
	public static class State extends ThrownItemRenderState {
		private float spinTicks;
		private float fade = 1.0F;
		private Identifier texture = Identifier.fromNamespaceAndPath(FullFunnyMod.MODID,
				"textures/item/empty_disc.png");
		private AABB ghostBox;
	}
}
