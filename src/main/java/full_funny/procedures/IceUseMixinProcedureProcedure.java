package full_funny.procedures;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import full_funny.network.FullFunnyModVariables;

public class IceUseMixinProcedureProcedure {

    /** 冰块"使用中"的总时长，与 IceUseMixin.onGetUseDuration 共用，避免两处魔数不一致。 */
    public static final int USE_DURATION_TICKS = 128000;

    /** 潜行放置窗口（tick）。 */
    private static final int PLACE_WINDOW_TICKS = 10;

    /**
     * 本次使用是否已经放置过冰块（防止一次右键放多块）。
     * 原来是一个 static boolean，多人服务器上所有玩家会互相干扰；
     * 这里按玩家 UUID 记录，并在换手 / 窗口结束时清理，不会无限增长。
     */
    private static final Map<UUID, Boolean> ICE_PLACED_THIS_USE = new ConcurrentHashMap<>();

    public static void execute(LivingEntity entity, Level world, ItemStack stack,
                               int remainingUseTicks) {

        if (!(entity instanceof Player player)) return;
        if (!stack.is(Items.ICE)) {
            ICE_PLACED_THIS_USE.remove(entity.getUUID());
            return;
        }

        UUID playerId = player.getUUID();
        int usedTicks = USE_DURATION_TICKS - remainingUseTicks;

        // ========== 新一次使用开始时重置标记 ==========
        if (usedTicks <= 0) {
            ICE_PLACED_THIS_USE.remove(playerId);
        }
        boolean alreadyPlaced = ICE_PLACED_THIS_USE.containsKey(playerId);
        if (usedTicks >= PLACE_WINDOW_TICKS) {
            // 放置窗口已过，及时释放记录
            ICE_PLACED_THIS_USE.remove(playerId);
        }

        // ========== 只有"潜行 + 右键"才放冰块，而且潜行时只放不射 ==========
        if (player.isShiftKeyDown()) {

            if (usedTicks < PLACE_WINDOW_TICKS && !alreadyPlaced) {
                BlockHitResult hit = raycastBlock(player, world);

                if (hit.getType() == HitResult.Type.BLOCK) {
                    BlockPos placePos = hit.getBlockPos().relative(hit.getDirection());

                    if (world.getBlockState(placePos).canBeReplaced()) {
                        world.setBlockAndUpdate(placePos, Blocks.ICE.defaultBlockState());
                        world.playSound(null, placePos, SoundEvents.STONE_PLACE,
                            SoundSource.BLOCKS, 1.0F, 1.0F);

                        // 客户端和服务端都挥手：客户端负责第一人称动画，服务端负责广播给其他人
                        player.swing(InteractionHand.MAIN_HAND, true);

                        if (!player.isCreative()) stack.shrink(1);
                        ICE_PLACED_THIS_USE.put(playerId, Boolean.TRUE);
                    }
                }
            }

            // 潜行 = 放置模式，无论有没有放成功都不射箭，避免误射
            return;
        }

        // ========== 弓同款蓄力曲线 ==========
        float chargeSeconds = usedTicks / 20.0F;
        float power = (chargeSeconds * chargeSeconds + chargeSeconds * 2.0F) / 3.0F;

        float projectileSpeed = power * 6.0F;
        if (projectileSpeed < 0.5F) {
            projectileSpeed = 0.5F;
        }

        // ========== 读取附魔等级 ==========
        var enchantmentRegistry = world.registryAccess()
            .lookupOrThrow(Registries.ENCHANTMENT);

        int quickChargeLevel = EnchantmentHelper.getItemEnchantmentLevel(
            enchantmentRegistry.getOrThrow(Enchantments.QUICK_CHARGE), stack);

        int multishotLevel = EnchantmentHelper.getItemEnchantmentLevel(
            enchantmentRegistry.getOrThrow(Enchantments.MULTISHOT), stack);

        int infinityLevel = EnchantmentHelper.getItemEnchantmentLevel(
            enchantmentRegistry.getOrThrow(Enchantments.INFINITY), stack);
        boolean hasInfinity = infinityLevel > 0;

        // 读取力量附魔等级
        int powerLevel = EnchantmentHelper.getItemEnchantmentLevel(
            enchantmentRegistry.getOrThrow(Enchantments.POWER), stack);

        int projectileCount = (multishotLevel > 0) ? 3 : 1;

        // ========== 副手就是"填装物" ==========
        // 副手放方块 / 龙息 / 回响碎片 → 塞进冰弹；副手空着 → 一颗普通冰块。
        // 这里刻意【不做拦截】（之前要求副手必须是特定物品，导致生存模式弹药用完后射不出去）。
        // 判据与旋风发射器的改装槽填装物共用 IceSubBlockRules。
        ItemStack offhand = player.getOffhandItem();
        boolean hasPayload = IceSubBlockRules.isPayload(offhand);

        // ========== 发射冰弹 ==========
        // 物品 NBT 只读一次，不必每发都复制一份
        net.minecraft.world.item.component.CustomData customData =
            stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag subBlockTag = customData == null ? null : customData.copyTag().getCompoundOrEmpty("SubBlock");
        if (subBlockTag != null && subBlockTag.isEmpty()) subBlockTag = null;

        for (int i = 0; i < projectileCount; i++) {
            full_funny.entity.IceEntity projectile =
                full_funny.entity.IceEntity.shoot(
                    world, player, player.getRandom(),
                    projectileSpeed, 0, 0,
                    quickChargeLevel
                );

            // 把力量等级写入弹射物 NBT
            projectile.getPersistentData().putInt("PowerLevel", powerLevel);

            // 多重射击：向左右各偏 10°
            if (multishotLevel > 0 && i != 1) {
                float yawOffset = (i == 0) ? -10.0F : 10.0F;
                float yaw = player.getYRot() + yawOffset;
                projectile.shootFromRotation(player,
                    player.getXRot(), yaw, 0.0F,
                    projectileSpeed, 0.0F);
            }

            // ★ 在这里就把副手填装物塞进弹射物。
            // 之前是等飞出第一 tick 时由 IceFlyTickProcedure 去读副手 —— 那样没法在发射时消耗副手
            // （副手一扣，飞行时就读不到了），而且多重射击会按"每发"扣一次。
            if (hasPayload) {
                projectile.setSubBlock(offhand);
            }

            // 复制 NBT SubBlock。
            // 读取方 IceHitProcedure 用 ItemStack.parseOptional(...getCompound("SubBlock"))
            // 解析，所以这里必须写 CompoundTag —— 原来写的是 String，读取端永远解析成空。
            if (subBlockTag != null) {
                projectile.getPersistentData().put("SubBlock", subBlockTag.copy());
            }
        }

        // ========== 消耗：主手冰块 1 个 + 副手填装物 1 个 ==========
        // 关键：无论射出几发（多重射击 3 发），这里都只扣一次 ——
        // 所以主手/副手各自只会减少 1 个。创造模式或有无限附魔则不消耗。
        // 只服务端扣，避免客户端也扣一份造成不同步。
        if (!world.isClientSide() && !player.isCreative() && !hasInfinity) {
            if (!stack.isEmpty()) {
                stack.shrink(1);        // 主手：投出去的冰块本身
            }
            if (hasPayload) {
                offhand.shrink(1);      // 副手：塞进去的填装物
            }
        }

        // ========== 播放 ice_shoot 音效 ==========
        world.playSound(
            null,
            player.getX(), player.getY(), player.getZ(),
            net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT
                .get(Identifier.parse("full_funny:ice_launch")).map(net.minecraft.core.Holder::value).orElse(null),
            SoundSource.PLAYERS,
            3.0F,
            1.0F
        );

        FullFunnyModVariables.ice_shoot_flag = true;
    }

    private static BlockHitResult raycastBlock(Player player, Level world) {
        Vec3 eyePos = player.getEyePosition(1.0F);
        Vec3 lookVec = player.getViewVector(1.0F);
        double reach = player.blockInteractionRange();
        Vec3 endPos = eyePos.add(lookVec.scale(reach));

        ClipContext context = new ClipContext(
            eyePos,
            endPos,
            ClipContext.Block.OUTLINE,
            ClipContext.Fluid.NONE,
            player
        );
        return world.clip(context);
    }
}