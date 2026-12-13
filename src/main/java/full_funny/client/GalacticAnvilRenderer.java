package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import org.jspecify.annotations.Nullable;

import full_funny.block.GalacticAnvilBlock;
import full_funny.block.entity.GalacticAnvilBlockEntity;

/**
 * 星界铁砧里物品的展示。
 *
 * <p>玩家要求：砧里有物品时，物品像被框在展示框上一样展示在方块内，
 * <b>不生成展示框实体</b>，只渲染物品本身。
 *
 * <p>铁砧顶面在模型里是 15/16 格高；这里把物品平放在顶面中心，绕 Y 转 45°，
 * 再绕 X 转 -90° 让物品正面朝上（和物品展示框里的平放观感一致）。
 *
 * <h2>26.1.2 渲染系统重写后的写法</h2>
 * <ul>
 *   <li>{@code BlockEntityRenderer<T, S extends BlockEntityRenderState>}：多了 RenderState 泛型，
 *       {@code render(...)} 拆成 {@link #extractRenderState}（收集数据）+
 *       {@link #submit}（提交绘制）。</li>
 *   <li>{@code ItemRenderer#renderStatic(...)} 不存在了。物品渲染改成
 *       {@link ItemModelResolver} 把 ItemStack 解析成 {@link ItemStackRenderState}，
 *       再由 {@code ItemStackRenderState#submit(...)} 提交。</li>
 *   <li>旧代码用的 {@code LightTexture.FULL_BRIGHT} 现在叫
 *       {@link LightCoordsUtil#FULL_BRIGHT}（数值完全一样：15728880）。</li>
 * </ul>
 */
public final class GalacticAnvilRenderer implements BlockEntityRenderer<GalacticAnvilBlockEntity, GalacticAnvilRenderer.GalacticAnvilRenderState> {

	private static final float TOP_Y = 15.0F / 16.0F + 0.005F;

	private final ItemModelResolver itemModelResolver;

	public GalacticAnvilRenderer(BlockEntityRendererProvider.Context context) {
		this.itemModelResolver = context.itemModelResolver();
	}

	@Override
	public GalacticAnvilRenderState createRenderState() {
		return new GalacticAnvilRenderState();
	}

	@Override
	public void extractRenderState(GalacticAnvilBlockEntity blockEntity, GalacticAnvilRenderState state, float partialTick,
			Vec3 cameraPosition, ModelFeatureRenderer.@Nullable CrumblingOverlay breakProgress) {
		BlockEntityRenderer.super.extractRenderState(blockEntity, state, partialTick, cameraPosition, breakProgress);
		ItemStack stack = blockEntity.getItem(0);
		// ★ 玩家要求：放置时物品头部朝“玩家右方”，之后固定跟随银河砧朝向。
		//   银河砧 FACING = 放置时玩家视线方向的反方向，所以
		//   look = FACING.getOpposite() 就是放置时玩家的视线；用它算出的右方
		//   与“玩家右方”一致，并且只依赖方块朝向，不再每帧读玩家 yaw。
		Direction facing = blockEntity.getBlockState().getValue(GalacticAnvilBlock.FACING);
		state.placeYaw = facing.getOpposite().toYRot();
		// FIXED = 物品展示框用的那套 display transform
		this.itemModelResolver.updateForTopItem(state.item, stack, ItemDisplayContext.FIXED, blockEntity.getLevel(), null,
				blockEntity.getBlockPos().hashCode());
	}

	@Override
	public void submit(GalacticAnvilRenderState state, PoseStack poseStack, SubmitNodeCollector submitNodeCollector, CameraRenderState camera) {
		if (state.item.isEmpty()) {
			return;
		}
		poseStack.pushPose();
		poseStack.translate(0.5D, TOP_Y, 0.5D);
		poseStack.mulPose(Axis.YP.rotationDegrees(-state.placeYaw));
		poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F));
		poseStack.mulPose(Axis.ZP.rotationDegrees(225.0F));
		poseStack.scale(0.5F, 0.5F, 0.5F);
		state.item.submit(poseStack, submitNodeCollector, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0);
		poseStack.popPose();
	}

	/** 砧里物品的渲染状态：26.1.2 下先在抽取阶段把数据准备好，提交阶段只读它。 */
	public static class GalacticAnvilRenderState extends BlockEntityRenderState {
		/** 已按 display context 解析好的物品渲染状态。 */
		public final ItemStackRenderState item = new ItemStackRenderState();

		/** 放置时玩家视线的水平朝向（度）。 */
		public float placeYaw;
	}
}
