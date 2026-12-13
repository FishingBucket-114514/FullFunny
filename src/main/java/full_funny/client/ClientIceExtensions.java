package full_funny.client;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;

import full_funny.FullFunnyConfig;

@EventBusSubscriber(modid = "full_funny", value = Dist.CLIENT)
public class ClientIceExtensions {

    @SubscribeEvent
    public static void register(RegisterClientExtensionsEvent event) {
        event.registerItem(new IClientItemExtensions() {

            // 第三人称：只在玩家使用冰块时，才渲染拉弓姿势
            @Override
            public HumanoidModel.ArmPose getArmPose(LivingEntity entityLiving, InteractionHand hand, ItemStack itemStack) {
                // 检查玩家是否正在使用这个物品
                if (entityLiving.isUsingItem() && entityLiving.getUseItem() == itemStack) {
                    return HumanoidModel.ArmPose.BOW_AND_ARROW;
                }
                // 不使用的时候返回 null，保持默认持物姿势
                return null;
            }

            // 第一人称：通过缩放实现"拉长"效果
            @Override
            public boolean applyForgeHandTransform(PoseStack poseStack, LocalPlayer player,
                                                   HumanoidArm arm, ItemStack itemInHand,
                                                   float partialTick, float equipProcess, float swingProcess) {
                if (!itemInHand.is(Items.ICE) || !FullFunnyConfig.iceThrowingEnabled()) {
                    return false;
                }

                int armOffset = (arm == HumanoidArm.RIGHT) ? 1 : -1;

                // ★ 关键：这个方法返回 true 会整段跳过原版的手部变换 —— 其中就包含挥手动画，
                // 所以第一人称下放置/破坏冰块时看不到挥手（第三人称是玩家模型另一条路径，正常）。
                // 这里手动补上原版那一套挥动偏移（与 ItemInHandRenderer 里同样的公式）。
                if (swingProcess > 0.0F) {
                    float swingX = -0.4F * Mth.sin(Mth.sqrt(swingProcess) * (float) Math.PI);
                    float swingY = 0.2F * Mth.sin(Mth.sqrt(swingProcess) * ((float) Math.PI * 2.0F));
                    float swingZ = -0.2F * Mth.sin(swingProcess * (float) Math.PI);
                    poseStack.translate(armOffset * swingX, swingY, swingZ);
                }

                // 基础位置（对齐原版弓的持握位置）
                poseStack.translate(armOffset * 0.56F, -0.52F, -0.72F);

                // 如果玩家正在使用这个物品，就进行拉长
                if (player.isUsingItem() && player.getUseItem() == itemInHand) {
                    // 计算拉弓进度 (0.0 到 1.0)
                    // 原版弓需要 20 tick 拉满，这里也按这个比例计算
                    int useTicks = itemInHand.getUseDuration(player) - player.getUseItemRemainingTicks();
                    float pullProgress = Math.min(1.0F, (float) useTicks / 20.0F);

                    // 核心：在 Z 轴方向（即前后方向）进行缩放，实现"拉长"视觉
                    // 系数从 1.0 到 1.3，表示最多拉长 30%，你可以调整这个数值
                    float stretchFactor = 1.0F + (pullProgress * 0.3F);

                    poseStack.scale(1.0F, 1.0F, stretchFactor);

                    // 拉弓时把物品稍微往里推一点，增强"拉"的视觉
                    poseStack.translate(0.0F, -0.05F, 0.1F);
                }

                // 返回 true：跳过原版渲染变换，使用我们设置的变换
                return true;
            }
        }, Items.ICE);
    }
}