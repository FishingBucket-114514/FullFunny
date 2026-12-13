package full_funny.procedures;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.hurtingprojectile.DragonFireball;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.minecraft.util.ARGB;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import org.jspecify.annotations.Nullable;
import full_funny.entity.IceEntity;
import full_funny.entity.BlackHoleEntity;
import full_funny.init.FullFunnyModEntities;
import full_funny.BlackHoleGameRule;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
@EventBusSubscriber
public class IceHitProcedure {
    /** 玩家最后一次执行的指令，供"命令方块"SubBlock 使用。玩家退出时清理。 */
    private static final Map<UUID, String> LAST_COMMANDS = new ConcurrentHashMap<>();
    /** 活跃的黑洞。服务器停止时必须清空，否则这些实例会一直持有 ServerLevel。 */
    private static final List<BlackHole> HOLES = new ArrayList<>();

    /** 由于 tick 异常被强制移除的黑洞次数（只用于日志/观测）。 */
    private static int cleanupFailureCount;
    /** 粒子和选项对象都是不可变的，提成常量避免每次命中/每 tick 重复分配。 */
    private static final BlockParticleOption DUST_PILLAR = new BlockParticleOption(ParticleTypes.DUST_PILLAR, Blocks.DIRT.defaultBlockState());
    private static final DustParticleOptions BLACK_DUST = new DustParticleOptions(ARGB.colorFromFloat(1.0F, 0.0F, 0.0F, 0.0F), 1.0F);
    // ==================== "吞方块"参数（仅硬度 < 0 的 SubBlock 生成的黑洞） ====================
    /** 每隔多少 tick 吸一批方块。 */
    private static final int DEVOUR_INTERVAL = 1;
    /** 吞噬/吸引半径（与黑洞的实体吸引半径共用同一个值）。 */
    /** DoseHoleGrow 关闭时的固定吸引/破坏半径：48 格，与黑洞半径无关。 */
    private static final double DEVOUR_RADIUS = 48.0;
    /**
     * 每 tick 打多少条射线。每条射线吃掉它前进方向上最近的合格方块。
     *
     * <p>为什么不能更高：半径 48 的完整球体是 4/3·π·48³ ≈ 46 万个方块，
     * 300 tick（15 秒）内吃干净等于每秒 3 万块 —— 服务器做不到。
     * 而且每吃一块都要跑一次战利品表并生成掉落物，所以这里的数字直接决定卡不卡。
     * 64 条/tick ≈ 15 秒约 1.9 万块（空腔半径约 16 格）。
     */
    private static final int RAYS_PER_PASS = 64;
    /** 射线向外推进的步长（格）。 */
    private static final double RAY_STEP = 1.0D;
    /**
     * 绝大多数方块的处理方式：<b>直接原地移除</b>。
     *
     * <p>只有每 tick 前 {@link #CARRY_PER_PASS} 个、且距离中心 {@link #CARRY_RADIUS} 以内的方块
     * 会变成掉落方块实体"飞"进来 —— 纯粹是为了留住吸入的视觉效果，
     * 不再真的靠飞行实体来搬运（那样吞吐量会被在飞上限卡死，而且黑洞一大就再也看不到吸入动画）。
     */
    private static final int CARRY_PER_PASS = 24;
    /** 愿意"飞"进来的方块离中心的最大距离。 */
    private static final double CARRY_RADIUS = 20.0D;
    /** 同时在飞的方块上限（吸入动画的主体）。 */
    private static final int MAX_CAPTURED_BLOCKS = 64;
    /** 每 tick 最多直接移除的方块数（硬上限，防止大半径时拖垮服务器）。 */
    private static final int MAX_DESTROY_PER_TICK = 256;
    /** 一条射线最多连续吃穿几格（否则每 tick 只能吃 64 格，48 格半径永远清不完）。 */
    private static final int MAX_BLOCKS_PER_RAY = 4;

    // ==================== DoseHoleGrow（黑洞属性成长）参数 ====================
    /**
     * 吞吐系数 K：吸入 + 破坏 = K · R²。
     * 基准点 —— R = 1.5 格时取默认吞吐 64 块/tick：K = 64 / 1.5² ≈ 28.44。
     * （原来是 R³，增幅太猛，已降为 R²：基准点不变，但半径变大时涨得慢得多。）
     */
    private static final double GROW_K = 64.0D / (1.5D * 1.5D);
    /** 吞吐不再设上限（按需求"无限上限"）—— 半径越大涨得越快，注意 TPS。 */
    /** 每 tick "清空范围内方块"的保险丝（正常范围根本吃不满）。 */
    private static final int INTERIOR_MAX_PER_TICK = 20000;
    /** 每吃掉这么多块，半径 +GROW_RADIUS_PER_STEP（= R1.5 时 2 tick 的吞吐量 64×2）。 */
    private static final int GROW_BLOCKS_PER_STEP = 128;
    /** 每次成长增加的半径（原来 0.15，增幅太大已调小）。 */
    private static final double GROW_RADIUS_PER_STEP = 0.05D;
    /** 每条射线最多抽干几格液体，避免一条射线把整片海洋抽空。 */
    private static final int MAX_FLUID_PER_RAY = 3;
    /** 消灭光源的扫描半径。 */
    private static final double LIGHT_RADIUS = 48.0D;
    /** 每 tick 扫描多少个坐标去找光源（48 格球体约 46 万格，300 tick 内扫得完）。 */
    private static final int LIGHT_SCAN_PER_TICK = 4096;
    /**
     * 黑洞的牵引速度（生物和方块共用）。
     *
     * <p>规格：5 格以内恒为"玩家飞行疾跑速度 × 1.35"，随后随距离缓慢递减，48 格时刚好为 0。
     * 玩家飞行疾跑 ≈ 21.78 m/s（创造飞行 10.89 m/s 的 2 倍），换算成每 tick ≈ 1.089 格。
     */
    private static double pullSpeed(double dist, double reach, Entity entity, double sphereRadius) {
        if (reach <= 0.0D) reach = PULL_ZERO_DISTANCE;
        double zero = Math.max(reach, PULL_FULL_DISTANCE + 0.1D);
        if (dist >= zero) return 0.0D;

        // ★ 回到"越近越快"的曲线并整体加快：
        //   边界 0.8 → 中段 3.0 → 贴到球心 6.0 格/tick，全程单调递增（二次形状）。
        double u = dist / zero;                                   // 1=边界, 0=球心
        double base = PULL_MIN_SPEED + (PULL_MAX_SPEED - PULL_MIN_SPEED) * (1.0D - u * u);
        if (dist < PULL_FULL_DISTANCE) {
            // 近距离再往前推一档，避免"到了中段就不加速了"
            base = PULL_MAX_SPEED + (PULL_CORE_SPEED - PULL_MAX_SPEED)
                 * (1.0D - dist / PULL_FULL_DISTANCE);
        }
        return Math.max(PULL_MIN_SPEED, Math.min(PULL_CORE_SPEED, base));
    }

    /** 5 格以内恒定的最大牵引速度 = 飞行疾跑 × 1.35。 */
    private static final double PULL_MAX_SPEED = 2.5D;
    /** 这个距离以内保持满速。 */
    private static final double PULL_FULL_DISTANCE = 5.0D;
    /** 到这个距离时牵引力刚好为 0（与吸引半径基准 16 格一致）。 */
    private static final double PULL_ZERO_DISTANCE = 16.0D;
    /** 贴到黑洞中心时的牵引速度：越近越快，5 格内继续从 PULL_MAX_SPEED 加速到这里。 */
    private static final double PULL_CORE_SPEED = 4.0D;
    /** 范围边界处的最小初速（有初速才拖得动远处实体）。 */
    private static final double PULL_MIN_SPEED = 1.5D;
    /** 回响碎片音爆的最小"射程"：比这更近的命中（多半是低速时砸在脚下）不放音爆。 */
    private static final double MIN_SONIC_BOOM_DISTANCE = 1.5D;
    /**
     * "喂黑洞"判定范围 = 黑洞当前吸引半径 × 这个系数。
     * 1.0 = 只要落在它的吸引范围内就不再生成新黑洞（默认，避免一炮出两个洞）。
     * 想让黑洞能靠得更近，把这个值调小（比如 0.3）。
     */
    private static final double FEED_ZONE_FACTOR = 1.0D;

    /** 兜底用的候选工具：原版没有"mineable/shears"这类标签，只能逐个试。 */
    private static final Item[] CANDIDATE_TOOLS = {
            Items.NETHERITE_PICKAXE, Items.NETHERITE_AXE, Items.NETHERITE_SHOVEL,
            Items.NETHERITE_HOE, Items.SHEARS, Items.NETHERITE_SWORD
    };
    /**
     * 给方块挑一把"对应工具"，让战利品表按正常采集结算。
     *
     * @return 空栈 = 空手即可（掉落表本来就不看工具）；
     *         null = 找不到能正常采集它的工具，调用方应该跳过这个方块，避免掉落凭空消失
     */
    @Nullable
    private static ItemStack toolForBlock(BlockState state) {
        if (!state.requiresCorrectToolForDrops()) return ItemStack.EMPTY;
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return new ItemStack(Items.NETHERITE_PICKAXE);
        if (state.is(BlockTags.MINEABLE_WITH_AXE)) return new ItemStack(Items.NETHERITE_AXE);
        if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) return new ItemStack(Items.NETHERITE_SHOVEL);
        if (state.is(BlockTags.MINEABLE_WITH_HOE)) return new ItemStack(Items.NETHERITE_HOE);
        if (state.is(BlockTags.SWORD_EFFICIENT)) return new ItemStack(Items.NETHERITE_SWORD);
        for (Item candidate : CANDIDATE_TOOLS) {
            ItemStack stack = new ItemStack(candidate);
            if (stack.isCorrectToolForDrops(state)) return stack;
        }
        return null;
    }
    @SubscribeEvent
    public static void onCommand(CommandEvent event) {
        CommandSourceStack source = event.getParseResults().getContext().getSource();
        ServerPlayer player = source.getPlayer();
        if (player == null) return;
        String command = event.getParseResults().getReader().getString();
        if (command.startsWith("/")) command = command.substring(1);
        if (!command.isEmpty()) LAST_COMMANDS.put(player.getUUID(), command);
    }
    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST_COMMANDS.remove(event.getEntity().getUUID());
    }
    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        for (BlackHole hole : HOLES) {
            hole.releaseCaptured();
                hole.releaseSuppressedGravity();   // ★ 黑洞消失/合并：还原被暂时关掉重力的实体
            hole.releaseSuppressedGravity();
            hole.discardVisual();
        }
        HOLES.clear();
        LAST_COMMANDS.clear();
    }
    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        // ★ 观测：副手拿"硬度 < 0 的方块" + 主手拿冰块时，动作栏实时显示最近黑洞的数据
        Iterator<BlackHole> it = HOLES.iterator();
        while (it.hasNext()) {
            BlackHole hole = it.next();
            try {
                hole.rebindIfStale();          // 世界重载后重新绑定 + 重建视觉实体
                if (!hole.tick()) it.remove();
            } catch (RuntimeException holeFailure) {
                // ★ 稳定性兜底：黑洞每 tick 要动方块 / 实体 / 掉落方块实体，任何一处
                //   （别的模组的方块、被移除的实体、并发改动的列表）抛异常都会打断整个
                //   服务端 tick 并直接崩档。这里把异常限制在"这一个黑洞"内：
                //   记录一次、把它从列表里摘掉（视觉实体一起清掉），世界继续跑。
                full_funny.FullFunnyMod.LOGGER.error(
                        "[blackhole] 单个黑洞 tick 失败，已安全移除该黑洞: {}", holeFailure.toString(), holeFailure);
                cleanupFailureCount++;
                try {
                    it.remove();
                    hole.discardVisual();
                } catch (RuntimeException ignored) {
                    // 清理失败也不能影响世界
                }
            }
        }
    }
    public static void spawnBlackHole(ServerLevel level, double x, double y, double z, Entity owner,
                                      BlockPos commandBlockPos, Block subBlockCommandType) {
        spawnBlackHole(level, x, y, z, owner, commandBlockPos, subBlockCommandType, false, null);
    }
    /**
     * @param devourBlocks true 时黑洞还会把附近方块拽进来粉碎（SubBlock 硬度 &lt; 0 时启用）
     * @param source       造出这个黑洞的弹射物；它自己不该被算作"喂给黑洞"的冰弹
     */
    public static void spawnBlackHole(ServerLevel level, double x, double y, double z, Entity owner,
                                      BlockPos commandBlockPos, Block subBlockCommandType, boolean devourBlocks,
                                      Projectile source) {
        HOLES.add(new BlackHole(level, x, y, z, owner, commandBlockPos, subBlockCommandType, devourBlocks, source));
    }
    public static void onIceHit(Level world, Projectile projectile, Entity hitEntity, BlockHitResult hitBlock) {
        if (!(world instanceof ServerLevel serverLevel)) return;
        double x, y, z;
        if (hitBlock != null) {
            x = hitBlock.getLocation().x;
            y = hitBlock.getLocation().y;
            z = hitBlock.getLocation().z;
        } else if (hitEntity != null) {
            x = hitEntity.getX();
            y = hitEntity.getY();
            z = hitEntity.getZ();
        } else {
            return;
        }
        ItemStack subBlockStack = ItemStack.OPTIONAL_CODEC.parse(
            world.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE),
            projectile.getPersistentData().getCompoundOrEmpty("SubBlock")
        ).result().orElse(ItemStack.EMPTY);
        float subHardness = 0.0F;
        Block subBlockType = null;
        boolean hasSubBlock = false;
        if (!subBlockStack.isEmpty() && subBlockStack.getItem() instanceof BlockItem blockItem) {
            subBlockType = blockItem.getBlock();
            subHardness = subBlockType.defaultBlockState().getDestroySpeed(null, null);
            hasSubBlock = true;
        }
        // 命中时立即生成一份 SubBlock 方块碎屑
        if (hasSubBlock) {
            spawnSubBlockDebris(serverLevel, subBlockType, x, y, z);
            // SubBlock 是音符盒 → 原地生成"一颗"音符粒子，效果和右键音符盒一致。
            // count = 0 时客户端只生成一颗、位置就是 (x,y,z)、音高由 maxSpeed * xDist 决定，
            // 正好能精确指定音高（count > 0 时速度会被高斯随机化，音高就乱了）。
            if (subBlockType == Blocks.NOTE_BLOCK) {
                double note = serverLevel.getRandom().nextInt(25);
                serverLevel.sendParticles(ParticleTypes.NOTE, x, y + 0.2D, z, 0,
                    note / 24.0D, 0.0D, 0.0D, 1.0D);
            }
        }
        // 龙息
        if (subBlockStack.getItem() == net.minecraft.world.item.Items.DRAGON_BREATH) {
            DragonFireball fireball = new DragonFireball(EntityType.DRAGON_FIREBALL, serverLevel);
            fireball.setOwner(projectile.getOwner());
            fireball.setPos(x, y, z);
            fireball.setDeltaMovement(0.0, -1.0, 0.0);
            serverLevel.addFreshEntity(fireball);
            return;
        }
        // TNT
        if (subBlockStack.getItem() == net.minecraft.world.item.Items.TNT
            || subBlockStack.getItem() == Blocks.TNT.asItem()) {
            serverLevel.explode(null, x, y, z, 4.0F, Level.ExplosionInteraction.NONE);
            serverLevel.setBlockAndUpdate(BlockPos.containing(x, y, z),
                Blocks.WATER.defaultBlockState());
            return;
        }
        // 回响碎片：打中方块或生物都会放音爆，但"贴脸命中"不算 ——
        // 低速射击常常一出膛就砸在脚下的方块上，那种情况不该炸出一发空音爆。
        if (subBlockStack.getItem() == net.minecraft.world.item.Items.ECHO_SHARD) {
            if (projectile.getOwner() instanceof LivingEntity living && living != hitEntity) {
                Vec3 from = living.getEyePosition();
                Vec3 to = new Vec3(x, y, z);
                if (from.distanceTo(to) >= MIN_SONIC_BOOM_DISTANCE) {
                    spawnSonicBoom(serverLevel, living, from, to);
                }
            }
            return;
        }
        // SubBlock 是命令方块 → 黑洞（顺带执行一次最后输入的命令）。
        // ★ 这里也必须 devourBlocks = true：命令方块同样满足"硬度 < 0"，
        //   按需求它开的黑洞要和基岩开的一样能摧毁方块。
        //   （之前这里走的是 7 参数重载，devourBlocks 默认 false ——
        //    结果用命令方块当 SubBlock 时黑洞只渲染、完全不吃方块。）
        if (subBlockType == Blocks.COMMAND_BLOCK
            || subBlockType == Blocks.CHAIN_COMMAND_BLOCK
            || subBlockType == Blocks.REPEATING_COMMAND_BLOCK) {
            spawnImpactEffects(serverLevel, x, y, z, 50.0F);
            BlockPos cmdPos = (hitBlock != null) ? hitBlock.getBlockPos() : BlockPos.containing(x, y, z);
            spawnBlackHole(serverLevel, x, y, z, projectile.getOwner(), cmdPos, subBlockType, true, projectile);
            return;
        }
        // ★ 只有 SubBlock 硬度 < 0（手里的冰块里塞的是基岩等）才触发黑洞，
        //   并且这个黑洞会额外把附近方块拽进来粉碎
        if (hasSubBlock && subHardness < 0.0F) {
            spawnImpactEffects(serverLevel, x, y, z, 50.0F);
            // 落点已经在某个黑洞的地盘里 → 喂给它（半径 +1），不再生成第二个黑洞。
            // 否则"往黑洞里补一发冰弹"会因为弹射物先砸到洞壁而多出一个新的小黑洞。
            if (feedNearbyBlackHole(serverLevel, x, y, z)) return;
            spawnBlackHole(serverLevel, x, y, z, projectile.getOwner(), null, null, true, projectile);
            return;
        }
        // ========== 沉重核心（Heavy Core）：半径 3 格内造成"同样摔落距离下重锤的伤害"，
        //            并掉落一个无法破坏的沉重核心物品实体 ==========
        if (subBlockType == Blocks.HEAVY_CORE) {
            Entity shooter = projectile.getOwner();
            // 摔落距离：弹射物与发射者取较大值
            float fallDistance = (float) projectile.fallDistance;
            if (shooter != null) {
                fallDistance = Math.max(fallDistance, (float) shooter.fallDistance);
            }

            // ★ 原版重锤的增伤公式（MaceItem.getAttackDamageBonus，逐段照抄）：
            //   d ≤ 3 格   : 4 × d
            //   3 < d ≤ 8  : 12 + 2 × (d - 3)
            //   d > 8      : 22 + (d - 8)
            //   再 + Density附魔（用原版同一个 hook）× d
            //   另外重锤本身只有 fallDistance > 1.5 才算重击（canSmashAttack）
            float bonus = 0.0F;
            DamageSource smashSource = (shooter instanceof ServerPlayer sp)
                ? serverLevel.damageSources().playerAttack(sp)      // 原版重锤走的就是玩家攻击伤害类型
                : serverLevel.damageSources().generic();
            if (fallDistance > 1.5F) {
                float d = fallDistance;
                float f2;
                if (d <= 3.0F) {
                    f2 = 4.0F * d;
                } else if (d <= 8.0F) {
                    f2 = 12.0F + 2.0F * (d - 3.0F);
                } else {
                    f2 = 22.0F + d - 8.0F;
                }
                float density = 0.0F;
                if (shooter instanceof LivingEntity le) {
                    density = net.minecraft.world.item.enchantment.EnchantmentHelper.modifyFallBasedDamage(
                        serverLevel, le.getMainHandItem(), hitEntity, smashSource, 0.0F);
                }
                bonus = f2 + density * d;
            }
            // 重锤基础攻击力 5 + 增伤
            float maceBonus = 5.0F + bonus;

            // ★ 增伤【直接写进硬度伤害公式】：
            //   硬度伤害 = SubBlock硬度 × 速度 + 速度 × 0.5 + 重锤增伤，再乘力量附魔倍率
            //   （原来是把整个伤害替换成重锤伤害，所以显得特别低）
            double hitSpeed = projectile instanceof IceEntity ice ? ice.getCachedSpeed() : 0.0D;
            if (hitSpeed <= 0.0D) {
                Vec3 motion = projectile.getDeltaMovement();
                hitSpeed = Math.sqrt(motion.x * motion.x + motion.y * motion.y + motion.z * motion.z);
            }
            int powerLevel = projectile.getPersistentData().getIntOr("PowerLevel", 0);
            float smashDamage = (float) (subHardness * hitSpeed + hitSpeed * 0.5D) + maceBonus;
            smashDamage *= (1.0F + 0.25F * powerLevel);
            if (smashDamage < 3.0F) {
                smashDamage = 3.0F;
            }

            // 半径 3 格内所有生物承受同样的伤害
            AABB smashBox = new AABB(x - 3.0D, y - 3.0D, z - 3.0D, x + 3.0D, y + 3.0D, z + 3.0D);
            for (LivingEntity victim : serverLevel.getEntitiesOfClass(LivingEntity.class, smashBox)) {
                victim.invulnerableTime = 0;
                if (!victim.hurtServer(serverLevel, smashSource, smashDamage)) {
                    // 防止生物免疫这个伤害类型：清掉无敌帧后换通用类型再打一次
                    victim.invulnerableTime = 0;
                    victim.hurtServer(serverLevel, serverLevel.damageSources().generic(), smashDamage);
                }
            }

            // 掉落"无法破坏"的沉重核心物品实体（setInvulnerable：火焰/岩浆/爆炸/仙人掌都摧毁不了它）
            ItemEntity coreDrop = new ItemEntity(serverLevel, x, y + 0.5D, z,
                new ItemStack(Items.HEAVY_CORE));
            coreDrop.setInvulnerable(true);
            serverLevel.addFreshEntity(coreDrop);

            // ★ 物品生成之后把 SubBlock 清空：这颗沉重核心已经被"用掉"了
            if (projectile instanceof IceEntity iceProjectile) {
                iceProjectile.setSubBlock(ItemStack.EMPTY);
            }

            spawnImpactEffects(serverLevel, x, y, z, 50.0F);
            return;
        }
        // ========== 击中方块 ==========
        if (hitBlock != null) {
            if (subHardness >= 30.0F) {
                double range = subHardness >= 50.0F ? 2.5D : 1.5D;
                AABB aoeBox = new AABB(x - range, y - range, z - range, x + range, y + range, z + range);
                DamageSource source = serverLevel.damageSources().flyIntoWall();
                float aoeDamage = subHardness >= 50.0F ? 12.0F : 6.0F;
                for (Entity target : world.getEntities(projectile, aoeBox)) {
                    if (target instanceof LivingEntity livingTarget) {
                        livingTarget.invulnerableTime = 0;
                        livingTarget.hurt(source, aoeDamage);
                    }
                }
                spawnImpactEffects(serverLevel, x, y, z, subHardness);
            } else if (subHardness >= 10.0F) {
                spawnImpactEffects(serverLevel, x, y, z, subHardness);
            }
            // 砸到方块 → 模拟"玩家空手右键这个方块"（门/活板门/按钮/拉杆/音符盒/营火…都会响应）
            simulateBareHandUse(serverLevel, projectile.getOwner(), hitBlock);
            return;
        }
        // ========== 击中实体 ==========
        if (hitEntity != null) {
            double speed = projectile instanceof IceEntity ice ? ice.getCachedSpeed() : 0.0D;
            if (speed <= 0.0) {
                Vec3 motion = projectile.getDeltaMovement();
                speed = Math.sqrt(motion.x * motion.x + motion.y * motion.y + motion.z * motion.z);
            }
            int powerLevel = projectile.getPersistentData().getIntOr("PowerLevel", 0);
            float powerMultiplier = 1.0F + 0.25F * powerLevel;
            float damage;
            if (hasSubBlock) {
                damage = (float) (subHardness * speed + speed * 0.5);
            } else {
                damage = (float) (speed * 0.5);
            }
            damage *= powerMultiplier;
            if (damage < 3.0F) damage = 3.0F;
            if (hitEntity instanceof LivingEntity living) {
                living.invulnerableTime = 0;
            }
            DamageSource source = serverLevel.damageSources().flyIntoWall();
            hitEntity.hurt(source, damage);
            if (subHardness >= 30.0F) {
                double range = subHardness >= 50.0F ? 2.5D : 1.5D;
                float aoeDamage = damage * 0.8F;
                AABB aoeBox = new AABB(x - range, y - range, z - range, x + range, y + range, z + range);
                for (Entity target : world.getEntities(hitEntity, aoeBox)) {
                    if (target instanceof LivingEntity livingTarget) {
                        livingTarget.invulnerableTime = 0;
                        livingTarget.hurt(source, aoeDamage);
                    }
                }
                spawnImpactEffects(serverLevel, x, y, z, subHardness);
            } else if (subHardness >= 10.0F) {
                spawnImpactEffects(serverLevel, x, y, z, subHardness);
            }
        }
    }
    public static void execute(LevelAccessor world, double x, double y, double z,
                               Entity entity, Entity immediatesourceentity) {
        // 原来是 (Level) world 强转，非 Level 的 LevelAccessor 会抛 ClassCastException
        if (entity != null && immediatesourceentity instanceof Projectile proj && world instanceof Level level) {
            onIceHit(level, proj, entity, null);
        }
    }
    public static void spawnSubBlockDebris(ServerLevel serverLevel, Block subBlockType,
                                           double x, double y, double z) {
        if (subBlockType == null) return;
        BlockState state = subBlockType.defaultBlockState();
        BlockParticleOption debris = new BlockParticleOption(ParticleTypes.BLOCK, state);
        serverLevel.sendParticles(debris, x, y, z, 30, 0.4, 0.4, 0.4, 0.15);
        serverLevel.sendParticles(debris, x, y + 0.2, z, 20, 0.3, 0.3, 0.3, 0.1);
        serverLevel.playSound(null, BlockPos.containing(x, y, z),
            state.getSoundType().getBreakSound(), SoundSource.BLOCKS, 1.0F, 1.0F);
    }
    public static void spawnSonicBoom(ServerLevel level, Entity source, Vec3 from, Vec3 to) {
        Vec3 dir = to.subtract(from).normalize();
        double distance = from.distanceTo(to);
        // 沿视线铺一条粒子线；避免每步都分配 Vec3
        for (double d = 0; d < distance; d += 0.5) {
            level.sendParticles(ParticleTypes.SONIC_BOOM,
                from.x + dir.x * d, from.y + dir.y * d, from.z + dir.z * d, 1, 0, 0, 0, 0);
        }
        level.playSound(null, BlockPos.containing(from.x, from.y, from.z),
            SoundEvents.WARDEN_SONIC_BOOM, SoundSource.HOSTILE, 3.0F, 1.0F);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class,
                new AABB(from, to).inflate(2.0))) {
            // ★ 音爆不再伤害玩家（不管是不是发射者，玩家一律跳过）
            if (target instanceof Player) continue;
            target.invulnerableTime = 0;
            target.hurt(level.damageSources().sonicBoom(source), 10.0F);
            Vec3 push = dir.scale(2.5);
            target.push(push.x, 0.5, push.z);
        }
    }
    /**
     * ★ 重锤重击特效：仅保留 dust_pillar 粒子，数量随硬度变化
     *   数量 = ceil((hardness - 15) / 2)，保底 1 个
     */
    public static void spawnImpactEffects(ServerLevel serverLevel, double x, double y, double z, float hardness) {
        // ===== 音效 =====
        serverLevel.playSound(null, BlockPos.containing(x, y, z),
            SoundEvents.MACE_SMASH_GROUND_HEAVY, SoundSource.PLAYERS, 1.0F, 1.0F);
        if (hardness >= 30.0F) {
            serverLevel.playSound(null, BlockPos.containing(x, y, z),
                SoundEvents.GENERIC_EXPLODE.value(), SoundSource.PLAYERS, 1.0F, 0.6F);
        }
        if (hardness >= 50.0F) {
            serverLevel.playSound(null, BlockPos.containing(x, y, z),
                SoundEvents.LIGHTNING_BOLT_THUNDER, SoundSource.WEATHER, 1.0F, 1.2F);
        }
        // ===== 粒子数量：ceil((硬度 - 15) / 2) =====
        int dustCount = (int) Math.ceil((hardness - 15.0F) / 2.0F);
        if (dustCount < 1) dustCount = 1;
        // 原来循环发 dustCount 个包，合并成一次发送（位置/扩散/速度为 0，效果等价）
        serverLevel.sendParticles(DUST_PILLAR, x, y, z, dustCount, 0.0, 0.0, 0.0, 0.0);
        // ===== 屏幕震动 =====
        float intensity;
        if (hardness >= 50.0F) intensity = 6.0F;
        else if (hardness >= 30.0F) intensity = 4.0F;
        else intensity = 2.0F;
        Vec3 impactPos = new Vec3(x, y, z);
        for (ServerPlayer player : serverLevel.players()) {
            if (canSeePoint(player, impactPos)) {
                shakePlayerCamera(player, intensity);
            }
        }
    }
    public static DustParticleOptions getBlackDust() {
        return BLACK_DUST;
    }
    public static boolean canSeePoint(Player player, Vec3 target) {
        Vec3 eyePos = player.getEyePosition();
        Vec3 toTarget = target.subtract(eyePos).normalize();
        Vec3 lookVec = player.getViewVector(1.0F).normalize();
        if (lookVec.dot(toTarget) < 0.0) return false;
        ClipContext context = new ClipContext(eyePos, target,
            ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player);
        BlockHitResult hit = player.level().clip(context);
        return hit.getType() == HitResult.Type.MISS;
    }
    public static void shakePlayerCamera(Player player, float intensity) {
        if (player == null) return;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        player.setYRot(yaw + (float)((Math.random() - 0.5) * intensity));
        player.setXRot(Mth.clamp(pitch + (float)((Math.random() - 0.5) * intensity), -90.0F, 90.0F));
    }
    // ==================== 黑洞球内部类 ====================
    public static class BlackHole {
        private ServerLevel level;
        private double x, y, z;
        private final Entity owner;
        private final BlockPos commandBlockPos;
        private final Block subBlockCommandType;
        /** 是否把附近方块拽进来粉碎（SubBlock 硬度 < 0 时启用）。 */
        private final boolean devourBlocks;
        /** 黑洞中心的方块坐标，用于扫描周围方块。 */
        private BlockPos center;
        /** 正在飞向中心的掉落方块实体。 */
        private final List<FallingBlockEntity> captured = new ArrayList<>();
        /** 被黑洞暂时关掉重力的实体：UUID -> 它本来是否就是无重力（离开范围时精确还原）。 */
        private final java.util.Map<UUID, Boolean> gravitySuppressed = new java.util.concurrent.ConcurrentHashMap<>();
        /** 3 tick 内的"转成方块实体"配额 = ceil(4R)，用完的方块直接卸载。 */
        private int carryQuota = 0;
        /** 客户端的视觉载体（真正的黑洞外观由 BlackHoleRenderer 画，不再用粒子）。 */
        private BlackHoleEntity visual;
        /** 造出这个黑洞的弹射物，用来避免"自己喂自己"。 */
        private final Projectile source;
        /** 被喂进来的、同样是硬度 < 0 的冰弹会让半径 +1。 */
        private double radiusBonus = 0.0D;
        /** DoseHoleGrow 下"吞噬方块"累积出来的半径（上限 = 基准半径 + 投喂加成）。 */
        private double devourRadiusBonus = 0.0D;
        /** 视觉上已经涨到的基准半径：投喂/吞噬的加成靠它每 tick 平滑追上去。 */
        private double visualBase = BASE_RADIUS;
        /** 每 tick 平滑成长的量（0.02 = 每秒 0.4 格），让"变大"是渐变而不是瞬间跳。 */
        private static final double GROW_SPEED_PER_TICK = 0.02D;
        /** 消化掉多少块就长一次半径（阈值 = R1.5 时 2 tick 的量）。 */
        private int devouredSinceGrow = 0;
        /** 本次吞噬 pass 实际移除了多少块（用于累积成长）。 */
        private int devouredThisPass = 0;
        /** 本 tick 的破坏预算（DoseHoleGrow 开 = K·R²，关 = 固定 64，与吞吐同一份数值）。 */
        private int devourBudgetPerTick = RAYS_PER_PASS;
        /** 上一 tick 的当前半径（供黑洞互相吸引/合并使用）。 */
        private double renderRadius = BASE_RADIUS;
        /** 已被更大的黑洞合并掉：下一 tick 直接退出并从列表移除。 */
        private boolean mergedAway = false;
        /** 黑洞间"引力常数"（调这个改相吸速度）。 */
        private static final double MERGE_G = 0.6D;
        /** 单 tick 最多靠近多少格。 */
        private static final double MERGE_MAX_STEP = 0.5D;
        /** 本次 pass 的射线数与吞噬距离（受 DoseHoleGrow 影响）。 */
        private int raysThisPass = RAYS_PER_PASS;
        private double reachThisPass = DEVOUR_RADIUS;
        /** 上一 tick 的"大小"（0~1），用来算"喂黑洞"的判定范围。 */
        private double lastSize = 0.0D;
        /** 被喂出来的额外寿命（tick）。每喂一发 +15 秒。 */
        private int lifetimeBonus = 0;
        /** 光源扫描游标。 */
        private int lightScanIndex = 0;
        private int age = 0;
        private static final int MAX_AGE = 300;
        private static final int SHRINK_START = 200;
        /** 每喂一发冰弹（半径 +1）给黑洞延长 15 秒寿命。 */
        private static final int LIFETIME_BONUS_PER_FEED = 200;   // ★ 投喂固定 +10 秒
        /** 开场缓出放大的持续 tick 数。 */
        private static final int EXPAND_TICKS = 12;
        private static final double BASE_RADIUS = 1.5;
        /** 吸引/吞噬半径基准：1.5 格半径时为 16 格。 */
        private static final double ATTRACT_RADIUS = 16.0;
        /** 光源扫描立方体的边长（-48..48）。 */
        private static final int LIGHT_SCAN_SPAN = 2 * (int) LIGHT_RADIUS + 1;
        public BlackHole(ServerLevel level, double x, double y, double z, Entity owner,
                         BlockPos commandBlockPos, Block subBlockCommandType, boolean devourBlocks,
                         Projectile source) {
            this.level = level;
            this.x = x;
            this.y = y;
            this.z = z;
            // ★ 没传 owner 时用发射者兜底（冰块弹射物的 owner）：
            //   否则这个黑洞没有归属，发射者自己进去就会被自己的黑洞杀死。
            if (owner == null && source != null && source.getOwner() instanceof Player shooter) {
                owner = shooter;
            }
            this.owner = owner;
            this.commandBlockPos = commandBlockPos;
            this.subBlockCommandType = subBlockCommandType;
            this.devourBlocks = devourBlocks;
            this.source = source;
            this.center = BlockPos.containing(x, y, z);
            // 视觉载体：让客户端有东西可以渲染。
            // 初始半径必须是 0 —— 之前直接给满半径，客户端会先看到一个正常大小的黑洞，
            // 下一 tick 半径被改成很小，看起来就是"突然出现 → 消失 → 再长出来"。
            BlackHoleEntity spawned = new BlackHoleEntity(FullFunnyModEntities.BLACK_HOLE.get(), level);
            spawned.setPos(x, y, z);
            spawned.setRenderRadius(0.0F);
            level.addFreshEntity(spawned);
            this.visual = spawned;
        }
        /** 黑洞结束时销毁视觉载体。 */
        public void discardVisual() {
            if (this.visual != null && !this.visual.isRemoved()) {
                this.visual.discard();
            }
        }
        /**
         * 当前实际的吸引半径（随黑洞大小变化）。
         * 出生那一瞬间 size 还是 0，给一个下限，免得刚生成的黑洞完全没有"地盘"。
         */
        public double currentAttractReach() {
            return ATTRACT_RADIUS * Math.max(lastSize, 0.25D);
        }
        /** 喂它一发冰弹：半径 +1，并且寿命延长 15 秒（下一 tick 起生效）。 */
        public void addRadiusBonus(double amount) {
            this.radiusBonus += amount * 0.75D;   // ★ 投喂一次只加 0.75 格半径
            this.lifetimeBonus += LIFETIME_BONUS_PER_FEED;
        }
        /**
         * 服务器是否已经卡到"冻结"级别（平均 tick 时间 > 60ms ≈ 低于 17 TPS）。
         * 日志里的 "Can't keep up! Running 13341ms or 266 ticks behind" 就是这种状态。
         */
        private long lastTickNanos = 0L;

        /**
         * 该黑洞所属的世界是否仍然是当前服务器加载着的世界。
         *
         * <p>退出世界再进入时，{@code ServerLevel} 会被重建，而 {@code HOLES} 是静态列表会跨世界残留；
         * 旧黑洞持有的旧 level 不在服务器的世界列表里 —— 这就是"重进游戏黑洞还在"的根因
         *（原来的视觉实体检查不可靠：世界被丢弃时实体不一定被 discard，isRemoved() 仍是 false）。
         */
        private boolean levelStillLoaded() {
            net.minecraft.server.MinecraftServer server = level.getServer();
            if (server == null) return false;
            for (net.minecraft.server.level.ServerLevel loaded : server.getAllLevels()) {
                if (loaded == level) return true;
            }
            return false;
        }
        private boolean isServerOverloaded() {
            // 用相邻两次 tick 的真实间隔判断卡顿：超过 120ms 就是"冻结"级
            //（1.21.1 的 MinecraftServer 没有 getAverageTickTime()，所以自己量）。
            long now = System.nanoTime();
            long delta = lastTickNanos == 0L ? 0L : (now - lastTickNanos) / 1_000_000L;
            lastTickNanos = now;
            return delta > 120L;
        }

        public boolean tick() {
            // ★ 游戏冻结（严重卡顿）时黑洞停止一切活动：
            //   不推进寿命、不做方块/实体操作、不改半径 —— 免得把卡顿滚成雪球。
            //   这里直接 return true（黑洞继续存在），连 age 都不增加，
            //   所以卡顿不会白白吃掉它的寿命，卡顿结束后自动恢复。
            if (isServerOverloaded()) {
                // ★ 卡顿时不做重活（清方块/射线/吸引），但必须把已经捕获的方块按时收尾：
                //   否则大半径下服务器持续卡顿 → 这些方块实体会永远留在世界里。
                drainFluidsInside(Math.max(renderRadius, BASE_RADIUS));   // 卡顿时也把内部流体排掉
                for (java.util.Iterator<FallingBlockEntity> it = captured.iterator(); it.hasNext(); ) {
                    FallingBlockEntity f = it.next();
                    if (f.isRemoved()) {
                        it.remove();
                        continue;
                    }
                    long spawn = f.getPersistentData().getLongOr("bhSpawn", 0L);
                    if (spawn == 0L) {
                        f.getPersistentData().putLong("bhSpawn", level.getGameTime());
                    } else if (level.getGameTime() - spawn > 120) {
                        f.discard();
                        it.remove();
                    }
                }
                return true;
            }
            age++;
            // 基础半径 = 基础值 + 投喂加成 + 吞噬成长加成。
            // 投喂/吞噬带来的半径不是瞬间跳变，而是每 tick 慢慢涨上来（GROW_SPEED_PER_TICK），
            // 这样冰块弹射物导致的变大在视觉上是平滑的。
            double targetBase = BASE_RADIUS + radiusBonus + devourRadiusBonus;
            if (visualBase < targetBase) {
                double remaining = targetBase - visualBase;
                // ★ 动画时长上限 4 tick：
                //   差值小（原本 ≤4 tick 就能走完）保持原速 GROW_SPEED_PER_TICK；
                //   差值大就把速度提到"正好 4 tick 走完"，避免大跳跃时慢慢爬。
                double stepPerTick = remaining <= GROW_SPEED_PER_TICK * 4.0D
                        ? GROW_SPEED_PER_TICK
                        : remaining / 4.0D;
                visualBase = Math.min(targetBase, visualBase + stepPerTick);
            } else {
                visualBase = targetBase;
            }
            double base = visualBase;

            // 每喂一发冰弹寿命 +15 秒：多出来的时间全部加在"满半径维持"阶段，
            // 收尾坍缩仍然是固定 100 tick
            int effectiveShrinkStart = SHRINK_START + lifetimeBonus;
            int effectiveMaxAge = MAX_AGE + lifetimeBonus;

            // ★ 被 /kill 之类要求死亡时：不直接消失，而是立刻进入"收缩阶段"，
            //   和寿命耗尽一样慢慢缩到 0 再死掉。
            if (visual != null && visual.isShrinkRequested() && age <= effectiveShrinkStart) {
                age = effectiveShrinkStart;
            }
            double currentRadius;
            if (age <= EXPAND_TICKS) {
                // 开场：从 0 开始缓出放大 —— 一开始迅速撑开，越接近满半径越慢
                double t = Mth.clamp((double) (age - 1) / EXPAND_TICKS, 0.0D, 1.0D);
                double eased = 1.0D - Math.pow(1.0D - t, 3.0D);
                currentRadius = base * eased;
            } else if (age <= effectiveShrinkStart) {
                currentRadius = base;
            } else {
                // 收尾：不再是匀速 —— 先慢后快地被"吸进去"（ease-in，前半段几乎不动，最后加速坍缩）
                // 想要反过来（先快后慢地"消散"）就把 progress * progress 换成
                // 1.0D - (1.0D - progress) * (1.0D - progress)
                double progress = (double)(age - effectiveShrinkStart) / (effectiveMaxAge - effectiveShrinkStart);
                currentRadius = base * (1.0D - progress * progress);
            }
            // 注意：只有收尾阶段半径为 0 才算"寿终"；开场那一 tick 半径本来就是 0
            if (age > effectiveShrinkStart && currentRadius <= 0.0) {
                // 黑洞消失：把还在飞的方块"松开"（恢复重力/碰撞、速度不变），让它们自己落地
                releaseCaptured();
                releaseSuppressedGravity();   // ★ 黑洞消失/合并：还原被暂时关掉重力的实体
                discardVisual();
                return false;
            }
            // 把当前半径同步给客户端渲染器（半径变化会立即发包）
            if (visual != null && !visual.isRemoved()) {
                visual.setRenderRadius((float) currentRadius);
            }
            renderRadius = currentRadius;
            // ★ 黑洞互相吸引，靠近到重叠就合并成一个更大的黑洞
            if (mergeNearbyHoles(currentRadius)) {
                return false;   // 本洞被吞并，退出并从列表移除
            }
            // 黑洞的"大小"（0~1）：吸引力强度、吸引半径、吞噬距离全都由它决定，
            // 这样开场成长和收尾坍缩时不会有"突然出现 / 突然消失"的突兀感
            double size = currentRadius / base;
            // ★ 吸实体 / 吸方块 / 破坏方块 三者共用同一个半径：
            //   和 DoseHoleGrow 下"清空方块"用的公式完全一致（含平方根增长），
            //   以前实体范围是线性、方块范围是平方根，两者对不上。
            double attractReach = BlackHoleGameRule.doseHoleGrow(level)
                ? ATTRACT_RADIUS * Math.sqrt(Math.max(currentRadius, 0.1D) / BASE_RADIUS) * size
                : DEVOUR_RADIUS * size;
            // ★ 把服务端算出的实际半径同步给实体，客户端（粒子/方块飞行/缩小）据此对齐
            if (visual != null) {
                // ★ 规则 blackHoleAffectsPlayers 关闭时写 0：
                //   客户端（玩家吸引 mixin）据此判断"不要吸玩家"，否则规则关了也照吸。
                visual.setRenderReach(BlackHoleGameRule.affectsPlayers(level) ? (float) attractReach : 0.0F);
            }
            lastSize = size;
            AABB attractBox = new AABB(x - attractReach, y - attractReach, z - attractReach,
                                       x + attractReach, y + attractReach, z + attractReach);
            AABB killBox = new AABB(x - currentRadius, y - currentRadius, z - currentRadius,
                                    x + currentRadius, y + currentRadius, z + currentRadius);
            // 吸引所有实体（包括玩家和发射者自己）；除了物品和经验球，进入击杀半径的一律直接杀死
            // 玩家是否受影响由游戏规则 blackHoleAffectsPlayers 决定（默认开）
            boolean attractsPlayers = BlackHoleGameRule.affectsPlayers(level);
            // ★ 修复「吸一段时间后崩溃」：被吸引的实体里可能包含别处已经 discard / 换世界的实体，
            //   直接 setPos / setDeltaMovement / discard 它们会抛 IllegalArgumentException /
            //   NullPointerException 把整个 tick 打断。这里只处理"还活着、还在同一个世界"的实体，
            //   并且整段用 try/catch 兜住单个实体，绝不让一个坏实体拖垮整个黑洞 tick。
            for (Entity entity : level.getEntitiesOfClass(Entity.class, attractBox)) {
                if (entity instanceof BlackHoleEntity) continue;
                if (entity.isRemoved() || entity.level() != level) continue;
                try {
                // 被拽进来的掉落方块有自己的结算流程，不参与下面的吸引/击杀
                // ★ 按需求：所有非玩家实体进入黑洞的一瞬间就卸载 ——
                //   连黑洞自己捕获的掉落方块也不再豁免（它们在碰到黑球表面时立即消失）。
                if (entity instanceof FallingBlockEntity && captured.contains(entity)) {
                    captured.remove(entity);
                    entity.discard();
                    continue;
                }
                // 游戏规则关掉时：玩家既不被吸，也不会被黑洞杀死
                if (entity instanceof Player && !attractsPlayers) continue;   // 规则关闭才不吸玩家

                double dx = x - entity.getX();
                double dy = y - (entity.getY() + entity.getBbHeight() * 0.5D);
                double dz = z - entity.getZ();
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (dist >= 0.1) {
                    // 吸引力大小也随黑洞大小变化
                    double speed = pullSpeed(dist, attractReach, entity, currentRadius) * size;
                    double step = Math.min(speed, dist);
                    Vec3 toward = new Vec3(dx / dist, dy / dist, dz / dist).scale(step);
                    entity.setDeltaMovement(toward);
                    entity.needsSync = true;
                    // ★ 除了速度，还直接把坐标挪过去（服务端权威位移）。
                    //   只设速度时，生物的 travel() 每 tick 会用 AI 输入重建速度，
                    //   实测站桩生物就是不动；直接改坐标才能保证真的被拖向中心。
                    //   （玩家位置是客户端权威的，所以玩家主要靠速度分量推动。）
                    if (!(entity instanceof Player) && !(entity instanceof Projectile)) {
                        entity.setPos(entity.getX() + toward.x,
                                      entity.getY() + toward.y,
                                      entity.getZ() + toward.z);
                    }
                    if (entity instanceof LivingEntity) {
                        entity.hurtMarked = true;
                    }
                }
                // ★ 进入黑洞范围的实体：暂时不受重力（记录原状态，离开/黑洞消失时还原）
                if (dist <= attractReach) {
                    suppressGravity(entity);
                }
                // ★ 不是黑洞造出来的掉落方块实体（例如天然沙砾）：1/7 概率直接卸载
                if (entity instanceof FallingBlockEntity && !captured.contains(entity)
                        && level.getRandom().nextInt(7) == 0) {
                    entity.discard();
                    continue;
                }

                // 黑洞内部：速度归零（被"定住"在黑洞里）
                // 重力由上面的 suppressGravity 处理（进范围就暂时关掉，离开或黑洞消失时还原）
                if (dist <= currentRadius) {
                    entity.setDeltaMovement(Vec3.ZERO);
                    if (entity instanceof LivingEntity) {
                        entity.hurtMarked = true;
                    }
                }
                // ★ 被黑洞拽进来的掉落方块有自己的结算流程（飞到中心再粉碎）：
                //   必须在这里豁免，否则它们一进击杀半径就被下面这条"非玩家实体一律卸载"干掉。
                // ★ 按需求：所有非玩家实体进入黑洞的一瞬间就卸载 ——
                //   连黑洞自己捕获的掉落方块也不再豁免（它们在碰到黑球表面时立即消失）。
                if (entity instanceof FallingBlockEntity && captured.contains(entity)) {
                    captured.remove(entity);
                    entity.discard();
                    continue;
                }
                // 注意：物品和经验球【不再豁免】—— 所有非玩家实体一视同仁，进入击杀半径就直接卸载。
                // 也就是说黑洞挖出来的掉落物（生成在中心）会被它自己一起吞掉。
                // 发射者本人仍然豁免（只被吸、会悬浮，不会死）
                // 注意：这里【不再】豁免发射者 —— 按需求"切生存模式也要被杀死"。
                // 如果以后想恢复"发射者免疫"，把下面这行改成 if (entity == owner) continue;
                // 喂黑洞：打死"同样塞着硬度 < 0 方块"的冰弹会让半径 +1、寿命 +15 秒
                if (entity instanceof IceEntity ice && ice != source && hasUnbreakableSubBlock(ice)) {
                    addRadiusBonus(1.0D);
                }
                // ★ 到这里才做"击杀/卸载"判定：killBox 只用来决定生死，
                //   不能再拿它拦在吸引之前（那样黑洞就只有"贴身"才吸得动实体）。
                if (!killBox.intersects(entity.getBoundingBox())) continue;
                // ★ 判定"模型是否完全在黑球内部"：取碰撞箱上离黑洞中心最远的那个角，
                //   它都在半径内 → 整个模型（碰撞箱）已经没入黑球 → 才处理。
                AABB box = entity.getBoundingBox();
                double fx = Math.max(Math.abs(box.minX - x), Math.abs(box.maxX - x));
                double fy = Math.max(Math.abs(box.minY - y), Math.abs(box.maxY - y));
                double fz = Math.max(Math.abs(box.minZ - z), Math.abs(box.maxZ - z));
                if (fx * fx + fy * fy + fz * fz > currentRadius * currentRadius) continue;

                // ★ 非玩家实体：碰撞箱只要"碰到"黑球就卸载（原来要求完全没入，会滞留）。
                //   玩家仍保持"完全没入才处理"，否则一靠近就被杀。
                if (!(entity instanceof Player)) {
                    AABB eb = entity.getBoundingBox();

                    double closestSqr = sqr(distToBox(eb.minX, eb.maxX, x))
                                      + sqr(distToBox(eb.minY, eb.maxY, y))
                                      + sqr(distToBox(eb.minZ, eb.maxZ, z));
                    if (closestSqr <= currentRadius * currentRadius) {
                        entity.discard();
                        continue;
                    }
                }
                if (entity instanceof Player player) {
                    // 生存/冒险玩家：造成 flyIntoWall 伤害
                    // 数值 = 生命吸收带来的黄心 + 最大生命值 + 2（保证致死）
                    if (!player.isCreative() && !player.isSpectator()) {
                        player.invulnerableTime = 0;
                        DamageSource bhSource = flyIntoWallSource();
                        // 按需求数值：生命吸收的黄心 + 最大生命值 + 2
                        player.hurt(bhSource, player.getAbsorptionAmount() + player.getMaxHealth() + 2.0F);
                        // 目的就是"用这个伤害类型杀死玩家"：护甲/保护附魔会把上一击减到不致死，
                        // 所以还活着就用同一个伤害类型补一击（播报与死因仍是 fly_into_wall）。
                        if (player.isAlive()) {
                            player.invulnerableTime = 0;
                            player.hurt(bhSource, 10000.0F);
                        }
                    }
                } else {
                    // 非玩家实体：完全没入黑球 → 直接卸载
                    entity.discard();
                }
                } catch (RuntimeException entityFailure) {
                    // 单个实体处理失败（已被移除 / 状态非法）：跳过它，黑洞继续工作。
                    // 用全限定名：这个文件没有 import full_funny.FullFunnyMod。
                    full_funny.FullFunnyMod.LOGGER.warn("[blackhole] 跳过异常实体 {}: {}",
                            entity.getType(), entityFailure.toString());
                }
            }
            // 经验球也不再单独吸到发射者身上了：按需求它们和物品一样，进黑洞就被卸载
            // ============ DoseHoleGrow：半径越大，吞吐/范围越大，吞噬还能反过来长半径 ============
            boolean grow = BlackHoleGameRule.doseHoleGrow(level);
            // 吞吐公式：吸入 + 破坏 = K · R³
            // 基准点取 R = 1.5 格时"当前默认吞吐 64 块/tick" → K = 64 / 1.5³ ≈ 18.96
            double raysNow = RAYS_PER_PASS;
            double reachNow = DEVOUR_RADIUS * size;
            if (grow) {
                // 吸入 + 破坏 = K · R²（不再设上限：无限增长）
                raysNow = GROW_K * currentRadius * currentRadius;
                // 范围随半径增长但不是线性：用平方根（R = 1.5 时正好是 10.25 格）
                reachNow = ATTRACT_RADIUS * Math.sqrt(Math.max(currentRadius, 0.1D) / BASE_RADIUS) * size;
            }
            raysThisPass = (int) Math.max(1.0D, Math.round(raysNow));
            // 同一份吞吐也作为"范围内清方块"的每 tick 预算，保证是持续吞噬而不是一口气清空
            devourBudgetPerTick = Math.min(raysThisPass, MAX_DESTROY_PER_TICK);
            // ★ 3 tick 内最多把 ceil(4R) 个方块转成掉落方块实体，其余的方块一律直接卸载
            if (age % 3 == 0) {
                carryQuota = (int) Math.ceil(4.0D * currentRadius);
            }
            reachThisPass = reachNow;
            devouredThisPass = 0;

            // 先推进已经在飞的方块（到达的就地粉碎、腾出名额），再吸下一批
            if (devourBlocks) {
                // ★ 一刻之内把"破坏范围"（reachThisPass，也就是吸引/破坏半径）内的所有方块清掉。
                //   原来是只清 currentRadius 球体 + 外围随机射线，射线覆盖不全 →
                //   "位置高但在范围内却没被破坏"就是这么来的。现在改成整个范围球体全扫，
                //   保证范围内一个都不剩；上限只是保险丝。
                restoreGravityOutside(attractReach);
                consumeInterior(reachThisPass);
                drainFluidsInside(currentRadius);
                pullCapturedBlocks(size, currentRadius, reachThisPass);
                if (age % DEVOUR_INTERVAL == 0) {
                    devourNearbyBlocks(reachThisPass);
                }
                // 顺手消灭 48 格半径内的光源（每 tick 扫一部分）
                extinguishLightSources();

                // 吞噬累积 → 长半径：每吃掉 128 块（= R1.5 时 2 tick 的量）就 +0.15 格，
                // 并按"投入黑洞融合"的同一公式延长寿命（+1 格 = +15 秒）。
                if (grow) {
                    devouredSinceGrow += devouredThisPass;
                    while (grow && devouredSinceGrow >= GROW_BLOCKS_PER_STEP) {
                        devouredSinceGrow -= GROW_BLOCKS_PER_STEP;
                        // ★ 成长上限：吞噬方块带来的半径，永远小于 (1.5 + 投喂冰块带来的半径)。
                        //   例：1.5 的黑洞被投喂到 3.0（radiusBonus = 1.5）时，
                        //   吞噬成长最多停在 1.5 + 1.5 = 3.0 格以内。
                        if (devourRadiusBonus + GROW_RADIUS_PER_STEP > BASE_RADIUS + radiusBonus) break;
                        devourRadiusBonus += GROW_RADIUS_PER_STEP;
                        lifetimeBonus += 4;   // ★ 吸方块：每 +1.25 格半径 +5 秒 → 每 0.05 格 +4 tick
                    }
                }
            }

            handleSpecialBlock();
            return true;
        }
        /** 这个冰弹里塞的是不是硬度 &lt; 0 的方块（基岩、屏障之类）。 */
        private static boolean hasUnbreakableSubBlock(IceEntity ice) {
            ItemStack subBlock = ice.getSubBlock();
            if (subBlock.isEmpty() || !(subBlock.getItem() instanceof BlockItem blockItem)) return false;
            return blockItem.getBlock().defaultBlockState()
                    .getDestroySpeed(ice.level(), ice.blockPosition()) < 0.0F;
        }
        /**
         * 从中心向随机方向打射线，每条吃掉该方向上最近的合格方块。
         * 用射线而不是遍历球体：半径 64 的球体有 110 万个坐标，根本遍历不动。
         * 流体直接穿过；硬度 &lt; 0 的方块（基岩、屏障、命令方块…）会挡住射线。
         */
        private void devourNearbyBlocks(double reach) {
            // 黑洞还很小的时候先不乱吞，等它长起来
            if (reach < RAY_STEP) return;
            RandomSource random = level.getRandom();
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            // 这一 tick 已经"飞"出去几个方块（只留几个当视觉点缀）
            int carriedThisPass = 0;
            // 这一 tick 直接移除的方块数（只用于诊断日志）
            int eatenThisPass = 0;
            for (int ray = 0; ray < raysThisPass; ray++) {
                // 球面上均匀分布的随机方向
                double theta = random.nextDouble() * Math.PI * 2.0D;
                double cosPhi = random.nextDouble() * 2.0D - 1.0D;
                double sinPhi = Math.sqrt(1.0D - cosPhi * cosPhi);
                double dirX = sinPhi * Math.cos(theta);
                double dirY = cosPhi;
                double dirZ = sinPhi * Math.sin(theta);
                int drained = 0;
                int eatenByRay = 0;
                for (double r = 0.0D; r <= reach; r += RAY_STEP) {
                    cursor.set(center.getX() + (int) Math.round(dirX * r),
                               center.getY() + (int) Math.round(dirY * r),
                               center.getZ() + (int) Math.round(dirZ * r));
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir()) continue;
                    // 流体：直接消除，并把紧邻的流体一起带走（否则旁边的水会立刻流回来补上）
                    if (!state.getFluidState().isEmpty()) {
                        if (drained < MAX_FLUID_PER_RAY) {
                            BlockPos fluidPos = cursor.immutable();
                            level.removeBlock(fluidPos, false);
                            removeNeighbourFluids(fluidPos);
                            drained++;
                        }
                        continue;
                    }
                    // ★ 无硬度限制：连基岩也照吃不误（原来这里会 break 挡住射线）
                    BlockPos pos = cursor.immutable();
                    // 小概率：变成掉落方块实体被吸过去破坏（每 tick 最多 CARRY_PER_PASS 个，纯视觉）
                    if (carriedThisPass < CARRY_PER_PASS && r <= CARRY_RADIUS
                            && !state.hasBlockEntity() && captured.size() < MAX_CAPTURED_BLOCKS) {
                        carriedThisPass++;
                        FallingBlockEntity falling = FallingBlockEntity.fall(level, pos, state);
                        falling.setNoGravity(true);
                        falling.noPhysics = true;
                        falling.setDeltaMovement(0.0D, 0.0D, 0.0D);
                        captured.add(falling);
                    } else {
                        // 其余情况：直接原地移除，不产生碎屑粒子
                        destroyInPlace(pos, state);
                        eatenThisPass++;
                        devouredThisPass++;   // ★ 射线吃掉的同样计入成长累积
                    }
                    // 一条射线可以连续吃穿好几格，否则 48 格半径永远清不完
                    if (++eatenByRay >= MAX_BLOCKS_PER_RAY) break;
                }
            }

            // 临时诊断：每 5 秒打一行，确认吞噬到底有没有在跑（定位完可以删掉）
            if (age % 100 == 0) {
                full_funny.FullFunnyMod.LOGGER.info(
                    "[blackhole] age={} devour={} reach={} eatenThisTick={} carriedTotal={} inFlight={}",
                    age, devourBlocks, String.format("%.1f", reach), eatenThisPass, carriedThisPass, captured.size());
            }
        }
        /**
         * 消灭周围的光源：每 tick 扫描球体内的一部分坐标，遇到会发光的方块就打掉。
         * 48 格球体约 46 万格，按每 tick {@link #LIGHT_SCAN_PER_TICK} 格扫，约 113 tick 扫完一遍。
         */
        private void extinguishLightSources() {
            int span = LIGHT_SCAN_SPAN;
            int total = span * span * span;
            int half = (int) LIGHT_RADIUS;
            double radiusSqr = LIGHT_RADIUS * LIGHT_RADIUS;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            for (int scanned = 0; scanned < LIGHT_SCAN_PER_TICK && lightScanIndex < total; scanned++, lightScanIndex++) {
                int dx = lightScanIndex / (span * span) - half;
                int dy = (lightScanIndex / span) % span - half;
                int dz = lightScanIndex % span - half;
                if (dx * dx + dy * dy + dz * dz > radiusSqr) continue;
                cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                BlockState state = level.getBlockState(cursor);
                if (state.isAir()) continue;
                if (state.getLightEmission(level, cursor) <= 0) continue;
                if (state.getDestroySpeed(level, cursor) < 0.0F) continue;
                if (toolForBlock(state) == null) continue;
                destroyInPlace(cursor.immutable(), state);
            }
        }
        /** 每 tick 把在飞的方块拽向中心，够近就粉碎。size = 黑洞当前大小（0~1）。 */
        private void pullCapturedBlocks(double size, double holeRadius, double reach) {
            if (captured.isEmpty()) return;
            Iterator<FallingBlockEntity> iterator = captured.iterator();
            while (iterator.hasNext()) {
                FallingBlockEntity falling = iterator.next();
                if (falling.isRemoved()) {
                    iterator.remove();
                    continue;
                }
                double dx = x - falling.getX();
                double dy = y - falling.getY();
                double dz = z - falling.getZ();
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                // ★ 只有被黑洞【完全包裹住】时才卸载：
                //   方块中心到黑洞中心的距离 ≤ 半径 - 半个方块（0.5）才算完全在里面
                double envelopDistance = Math.max(holeRadius - 0.5D, 0.4D);
                if (dist <= envelopDistance) {
                    shatter(falling);
                    iterator.remove();
                    continue;
                }
                // ★ 服务端【不再】挪动掉落方块的位置：
                //   客户端有一个 mixin 专门负责它们的飞行（因为原版 FallingBlockEntity 不应用位置包），
                //   两边同时挪会互相打架 —— 表现就是方块"原地抽搐"。
                //   服务端只负责：到时间就结算掉，保证列表不会塞满。
                falling.setDeltaMovement(Vec3.ZERO);
                // ★ 服务端也把它挪过去（客户端 mixin 负责显示，两边同一个公式，不会打架）
                double step = Math.min(pullSpeed(dist, reach, falling, holeRadius) * size, dist);
                falling.setPos(falling.getX() + dx / dist * step,
                               falling.getY() + dy / dist * step,
                               falling.getZ() + dz / dist * step);
                // ★ 超时必须用游戏时间：FallingBlockEntity 不调用 baseTick，tickCount 永远是 0，
                //   之前用 tickCount 判定等于永远不超时 —— 方块变小后一直不卸载就是这个原因。
                long bhSpawn = falling.getPersistentData().getLongOr("bhSpawn", 0L);
                if (bhSpawn == 0L) {
                    falling.getPersistentData().putLong("bhSpawn", level.getGameTime());
                } else if (level.getGameTime() - bhSpawn > 120) {
                    shatter(falling);
                    iterator.remove();
                }
            }
        }
        /**
         * 黑洞消失时松开还在飞的方块：恢复重力和碰撞、速度保持不变，让它们自己落地。
         * （原来是把它们当场粉碎并结算掉落物，现在按需求改成"松开、速度不变"。）
         */
        /**
         * 世界重新加载后重新绑定 + 重建视觉实体。
         *
         * <p>退出存档再进入时 ServerLevel 会被重建：旧黑洞仍留在静态列表里（按需求不清除），
         * 但它绑的是已作废的旧世界、视觉实体也随旧世界消失 —— 所以看起来"黑洞消失了"。
         * 这里把 level 换成同维度的新世界，并按原坐标重建视觉实体，黑洞就"看得见、能用"了。
         */
        public void rebindIfStale() {
            // ★ 退出存档再进入时，旧 level 的 getServer() 仍指向"已停止的旧服务器"，
            //   光查世界列表会漏判 —— 所以还要确认服务器仍在运行。
            net.minecraft.server.MinecraftServer owner = level.getServer();
            if (owner != null && owner.isRunning() && levelStillLoaded()
                    && visual != null && !visual.isRemoved() && visual.level() == level) {
                return;
            }
            if (owner == null || !owner.isRunning()) {
                // 旧服务器已停止：从"当前正在跑的那个服务器"里找同维度世界。
                // 找不到就等下一 tick（世界还没加载完时属正常）。
            }
            // ★ 必须用"当前正在运行的服务器"：旧 level 的 getServer() 指向已停止的旧服务器，
            //   从它那里拿到的还是旧世界 —— 这正是黑洞重建失败的原因。
            net.minecraft.server.MinecraftServer server =
                    net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            if (server == null) return;
            net.minecraft.server.level.ServerLevel fresh = server.getLevel(level.dimension());
            if (fresh == null) return;
            level = fresh;
            // ★ 关键：旧视觉实体属于旧世界，它【不会】被标记 isRemoved —— 必须强制重建，
            //   否则 spawnVisual() 会因为"旧实体看似还在"直接 return，黑洞依旧看不见。
            if (visual == null || visual.isRemoved() || visual.level() != level) {
                visual = null;
                spawnVisual();
            }
        }

        /** 按当前坐标重建黑洞的视觉实体（世界重载后调用）。 */
        public void spawnVisual() {
            if (visual != null && !visual.isRemoved()) return;
            BlackHoleEntity spawned = new BlackHoleEntity(FullFunnyModEntities.BLACK_HOLE.get(), level);
            spawned.setPos(x, y, z);
            spawned.setRenderRadius(0.0F);
            level.addFreshEntity(spawned);
            this.visual = spawned;
        }

        public void releaseCaptured() {
            // ★ 黑洞消失时直接把捕获的方块实体【卸载】。
            //   原来只是"放开"（恢复重力/碰撞），结果它们会留在世界里不消失 ——
            //   尤其是被误转成实体的流体/"空方块"根本没有模型、也永远不落地。
            for (FallingBlockEntity falling : captured) {
                if (!falling.isRemoved()) {
                    falling.discard();
                }
            }
            captured.clear();
        }
        /**
         * 一刻之内清空"黑洞内部"：遍历半径 radius 的整个球体，把所有硬度 ≥ 0 的方块
         * 直接移除（不查战利品表、不生成掉落物、不发粒子）。
         * 目的就是不留任何残留 + 把内存占用压到最低；上限只是保险丝，正常半径吃不满。
         */
        private void consumeInterior(double radius) {
            int r = (int) Math.ceil(radius);
            if (r <= 0) return;
            double rSqr = radius * radius;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            // ★ 每 tick 只吃"这个半径该有的吞吐量"（DoseHoleGrow 开 = K·R²，关 = 固定 64），
            //   而不是把整个范围一口气清空 —— 否则 16 格半径的球体（≈1.7 万块）会在一秒内被吃光，
            //   玩家看到的就是"只在开始吸了一下、然后什么都不吸了"。
            //   被吃掉的格子变成空气，下一 tick 遍历自然推进到更深处，
            //   于是形成一条由内向外滚动的吞噬前沿，吸入动画能持续十几秒。
            int budget = devourBudgetPerTick;
            if (budget <= 0) return;
            // 不再按"每 tick 前几个"转实体，改成每块独立 1/7 概率（见下面的分支）

            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dy * dy + dz * dz > rSqr) continue;
                        cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                        BlockState state = level.getBlockState(cursor);
                        if (state.isAir()) continue;
                        BlockPos pos = cursor.immutable();

                        // ★ 流体（水/岩浆）绝不做成掉落方块实体：它们没有方块模型，
                        //   变成实体会渲染成"空方块"而且永远不落地。
                        //   按需求"流体直接消除并带走周围流体"处理。
                        if (!state.getFluidState().isEmpty()) {
                            // ★ 遍历到流体就直接移除，且【不消耗预算、不提前返回】：
                            //   保证黑洞范围内的流体一定会被清干净（水/岩浆都不会残留），
                            //   也不参与"吸入动画"（流体没有模型，转成实体就是那种空方块线框）。
                            // ★ 直接替换成空气（连同流体一起），不留残渍
                            level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                            removeNeighbourFluids(pos);
                                                        continue;
                        }
                        // ★ 7 分之 1 概率转成掉落方块实体（吸入动画：飞向中心 → 变小 → 被包裹后消失），
                        //   其余 7 分之 6 直接移除（无硬度限制、不生成粒子、不掉落物）
                        if (carryQuota > 0 && !state.hasBlockEntity()
                                && captured.size() < MAX_CAPTURED_BLOCKS) {
                            carryQuota--;
                            FallingBlockEntity falling = FallingBlockEntity.fall(level, pos, state);
                            falling.setNoGravity(true);      // 暂时去掉重力影响
                            falling.noPhysics = true;        // 永远不落地、不变回方块
                            falling.setDeltaMovement(0.0D, 0.0D, 0.0D);
                            captured.add(falling);
                            if (--budget <= 0) return;
                            continue;
                        }
                        // 其余：直接移除（无硬度限制）——★ 顺便带走相邻流体，
                        //   做到"移除方块时流体同时消失"，不会留下水/岩浆残渍。
                        // ★ 直接替换成空气：方块与同格流体同时消失
                        level.setBlock(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 3);
                        removeNeighbourFluids(pos);
                        devouredThisPass++;
                        if (--budget <= 0) return;
                    }
                }
            }
        }

        /**
         * fly_into_wall 伤害源；如果有发射者就把它挂成攻击实体，
         * 这样死亡播报会是"XXX 在和 <发射者> 的战斗中 感受到了动能"这类带来源的格式，
         * 而不是无来源的通用播报。
         */
        private DamageSource flyIntoWallSource() {
            if (owner != null && owner.isAlive()) {
                return level.damageSources().source(net.minecraft.world.damagesource.DamageTypes.FLY_INTO_WALL, owner, owner);
            }
            return level.damageSources().flyIntoWall();
        }

        /**
         * ★ 黑洞之间的相互吸引与合并：
         * 两个洞互相拉着靠近（质量大的动得少），重叠时合并成一个更大的洞 ——
         * 半径加成、寿命加成、吞噬成长全部累加，视觉实体只留大的那个。
         *
         * @return true 表示本洞已被合并掉，该从列表移除。
         */
        private boolean mergeNearbyHoles(double myRadius) {
            BlackHole other = null;
            double best = Double.MAX_VALUE;
            for (BlackHole candidate : HOLES) {
                if (candidate == this || candidate.mergedAway || candidate.level != level) continue;
                double d = Math.sqrt(distSqrTo(candidate));
                if (d < best) {
                    best = d;
                    other = candidate;
                }
            }
            if (other == null) return false;

            double myMass = Math.max(myRadius, 0.1D);
            double otherMass = Math.max(other.renderRadius, 0.1D);
            double touch = (myMass + otherMass) * 0.5D;              // 重叠即合并
            double pullRange = (myMass + otherMass) * 2.0D + 8.0D;   // 引力作用范围
            if (best > pullRange) return false;

            if (best <= touch) {
                // ★ 合并规则（按需求）：
                //   合并后半径 = R + r/2（R = 大洞半径，r = 小洞半径），小黑洞消失；
                //   大黑洞朝小黑洞位移 rD/(R+r)（D = 两球心距离）——
                //   这正好等于"落在两者质心上"，看起来就是互相吸引后并合。
                BlackHole big = otherMass >= myMass ? other : this;
                BlackHole small = big == this ? other : this;
                double bigR = big.renderRadius;
                double smallR = small.renderRadius;
                double dist = best;
                if (bigR + smallR > 1.0E-4D) {
                    big.moveToward(small, smallR * dist / (bigR + smallR));
                }
                big.radiusBonus += smallR * 0.5D;          // 半径 = R + r/2
                big.devourRadiusBonus = Math.max(big.devourRadiusBonus, small.devourRadiusBonus);
                // ★ 合并后寿命 = 长寿命 + 0.5 × 短寿命（按"剩余寿命"计算）
                double bigLife = (MAX_AGE + big.lifetimeBonus) - big.age;
                double smallLife = (MAX_AGE + small.lifetimeBonus) - small.age;
                double mergedLife = Math.max(bigLife, smallLife) + 0.5D * Math.min(bigLife, smallLife);
                big.lifetimeBonus = (int) Math.round(Math.max(0.0D, mergedLife - MAX_AGE + big.age));
                big.carryQuota += small.carryQuota;
                small.discardMerged();
                return small == this;
            }

            // ★ 参考万有引力 F = G·M·m / D²（质量 ∝ 半径）：
            //   越近力越大（平方反比），双方都参与；位移与自身质量成反比，
            //   所以看上去是"互相被对方拉过去"。
            double total = myMass + otherMass;
            double force = MERGE_G * (myMass * otherMass) / (best * best);
            double move = Math.min(MERGE_MAX_STEP, force);
            moveToward(other, move * (otherMass / total));
            other.moveToward(this, move * (myMass / total));
            return false;
        }

        private double distSqrTo(BlackHole other) {
            double dx = other.x - x;
            double dy = other.y - y;
            double dz = other.z - z;
            return dx * dx + dy * dy + dz * dz;
        }

        private void moveToward(BlackHole target, double step) {
            if (step <= 0.0D) return;
            double dx = target.x - x;
            double dy = target.y - y;
            double dz = target.z - z;
            double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (d < 1.0E-4D) return;
            x += dx / d * step;
            y += dy / d * step;
            z += dz / d * step;
            center = BlockPos.containing(x, y, z);
            if (visual != null && !visual.isRemoved()) {
                visual.setPos(x, y, z);
            }
        }

        /** 被更大的洞吞并：清干净自己的一切痕迹。 */
        private void discardMerged() {
            mergedAway = true;
            releaseCaptured();
            releaseSuppressedGravity();
            if (visual != null && !visual.isRemoved()) {
                visual.discard();
            }
        }

        /** 进入范围：暂时关掉重力（记录它原本有没有重力）。 */
        private void suppressGravity(Entity entity) {
            // ★ 玩家不再被取消重力（玩家要求）：玩家自己按跳跃下落，
            //   黑洞只负责把他往中心拉，不改 noGravity。
            if (entity instanceof Player) {
                return;
            }
            UUID id = entity.getUUID();
            if (gravitySuppressed.containsKey(id)) {
                // 悬空期间一直清零坠落距离，否则黑洞消失后会累计成摔落伤害
                entity.fallDistance = 0.0F;
                return;
            }
            boolean was = entity.isNoGravity();
            gravitySuppressed.put(id, was);
            entity.fallDistance = 0.0F;
            if (!was) {
                entity.setNoGravity(true);
                if (entity instanceof LivingEntity) entity.hurtMarked = true;
            }
        }

        /** 把已经离开范围（或已消失）的实体的重力还原。 */
        private void restoreGravityOutside(double reach) {
            if (gravitySuppressed.isEmpty()) return;
            java.util.Iterator<java.util.Map.Entry<UUID, Boolean>> it = gravitySuppressed.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<UUID, Boolean> e = it.next();
                Entity entity = level.getEntities().get(e.getKey());
                if (entity == null) { it.remove(); continue; }

                double dx = x - entity.getX();
                double dy = y - entity.getY();
                double dz = z - entity.getZ();
                if (dx * dx + dy * dy + dz * dz <= reach * reach) continue;
                if (!Boolean.TRUE.equals(e.getValue())) {
                    entity.setNoGravity(false);
                    if (entity instanceof LivingEntity) entity.hurtMarked = true;
                }
                it.remove();
            }
        }

        /** 黑洞消失：把所有被暂时关掉重力的实体的重力还回去。 */
        public void releaseSuppressedGravity() {
            for (java.util.Map.Entry<UUID, Boolean> e : gravitySuppressed.entrySet()) {
                if (Boolean.TRUE.equals(e.getValue())) continue;
                Entity entity = level.getEntities().get(e.getKey());
                if (entity != null) {
                    entity.setNoGravity(false);
                    if (entity instanceof LivingEntity) entity.hurtMarked = true;
                }
            }
            gravitySuppressed.clear();
        }

        /** 点到区间 [min,max] 的距离（0 表示在区间内）。 */
        private static double distToBox(double min, double max, double v) {
            if (v < min) return min - v;
            if (v > max) return v - max;
            return 0.0D;
        }

        private static double sqr(double v) {
            return v * v;
        }

        /**
         * ★ 把黑球内部的流体全部清掉（不消耗破坏预算）：
         * 流体是半透明层，会渲染在"相机与黑球内壁之间"，所以光靠黑球挡不住、
         * 必须真的把它移除。只处理流体，格子上限用保险丝兜底。
         */
        private void drainFluidsInside(double radius) {
            int r = (int) Math.ceil(radius);
            if (r <= 0) return;
            double rSqr = radius * radius;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            int budget = INTERIOR_MAX_PER_TICK;
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        if (dx * dx + dy * dy + dz * dz > rSqr) continue;
                        cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                        if (level.getBlockState(cursor).getFluidState().isEmpty()) continue;
                        BlockPos pos = cursor.immutable();
                        level.removeBlock(pos, false);
                        removeNeighbourFluids(pos);
                        if (--budget <= 0) return;
                    }
                }
            }
        }

        private void shatter(FallingBlockEntity falling) {
            BlockState state = falling.getBlockState();
            // 不再发方块破坏粒子（按需求）；掉落物会被黑洞自己卸载，也不再模拟工具结算
            falling.discard();
        }
        /** 流体被吸走后，把紧邻的流体也一起消除，免得旁边的水/岩浆立刻流回来补上。 */
        private void removeNeighbourFluids(BlockPos pos) {
            for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                BlockPos neighbour = pos.relative(dir);
                if (!level.getFluidState(neighbour).isEmpty()) {
                    level.removeBlock(neighbour, false);
                }
            }
        }
        private void destroyInPlace(BlockPos pos, BlockState state) {
            // 掉落物反正会被黑洞自己卸载掉，所以这里【不再模拟玩家破坏】——
            // 不查战利品表、不收集、不生成物品实体，纯粹把方块移除，省掉大量内存与 CPU。
            BlockEntity blockEntity = level.getBlockEntity(pos);
            if (blockEntity instanceof Container container) {
                Containers.dropContents(level, pos, container);
            }
            level.removeBlock(pos, false);
        }
        private void handleSpecialBlock() {            if (subBlockCommandType == null) return;
            if (!(owner instanceof ServerPlayer sp)) return;
            String command = LAST_COMMANDS.get(sp.getUUID());
            if (command == null || command.isEmpty()) return;
            if (subBlockCommandType == Blocks.COMMAND_BLOCK) {
                if (age == 1) executeCommandAt(sp, sp.blockPosition(), command);
            } else if (subBlockCommandType == Blocks.CHAIN_COMMAND_BLOCK) {
                if (age == 1) {
                    executeCommandAt(sp, sp.blockPosition(), command);
                    executeForNearbyEntities(sp, command, 5.0);
                }
            } else if (subBlockCommandType == Blocks.REPEATING_COMMAND_BLOCK) {
                executeCommandAt(sp, sp.blockPosition(), command);
            }
        }
        private void executeForNearbyEntities(ServerPlayer sp, String command, double r) {
            AABB box = new AABB(x - r, y - r, z - r, x + r, y + r, z + r);
            List<LivingEntity> targets = level.getEntitiesOfClass(LivingEntity.class, box);
            for (LivingEntity living : targets) {
                if (living == owner) continue;
                executeCommandAt(sp, living.blockPosition(), command);
            }
        }
    }
    /**
     * 模拟"玩家空手右键这个方块"。
     *
     * <p>会打开 GUI 的方块（箱子 / 熔炉 / 工作台 / 铁砧 / 切石机…）一律跳过 ——
     * 这些方块都在 {@code getMenuProvider} 里提供界面，判空就能干净地排除掉，
     * 不会把界面弹到玩家脸上。其余方块按原版顺序来：先 useItemOn(空手)，
     * 没有消耗动作再走 useWithoutItem（门 / 活板门 / 按钮 / 拉杆 / 营火走的就是后者）。
     */
    private static void simulateBareHandUse(ServerLevel level, Entity owner, BlockHitResult hit) {
        if (hit == null || !(owner instanceof Player player)) return;

        BlockPos pos = hit.getBlockPos();
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return;
        // 会开界面的方块直接不处理
        if (state.getMenuProvider(level, pos) != null) return;

        try {
            net.minecraft.world.InteractionResult result = state.useItemOn(
                ItemStack.EMPTY, level, player, net.minecraft.world.InteractionHand.MAIN_HAND, hit);
            if (!result.consumesAction()) {
                state.useWithoutItem(level, player, hit);
            }
        } catch (Throwable ignored) {
            // 个别方块的前置条件不满足会抛异常，忽略即可
        }
    }

    /**
     * 落点是否已经落在某个黑洞的吸引范围内：是就给它半径 +1 并返回 true（不再生成新黑洞）。
     * 取最近的那个。判定范围 = 黑洞当前的吸引半径 × {@link #FEED_ZONE_FACTOR}。
     */
    private static boolean feedNearbyBlackHole(ServerLevel level, double x, double y, double z) {
        BlackHole best = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (BlackHole hole : HOLES) {
            if (hole.level != level) continue;
            double dx = hole.x - x;
            double dy = hole.y - y;
            double dz = hole.z - z;
            double distSqr = dx * dx + dy * dy + dz * dz;
            double reach = hole.currentAttractReach() * FEED_ZONE_FACTOR;
            if (distSqr <= reach * reach && distSqr < bestDistSqr) {
                bestDistSqr = distSqr;
                best = hole;
            }
        }
        if (best == null) return false;
        best.addRadiusBonus(1.0D);
        return true;
    }
    private static void executeCommandAt(ServerPlayer player, BlockPos pos, String command) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        CommandSourceStack source = server.createCommandSourceStack()
            .withLevel((ServerLevel) player.level())
            .withPosition(Vec3.atCenterOf(pos))
            .withPermission(LevelBasedPermissionSet.forLevel(PermissionLevel.OWNERS))
            .withEntity(player);
        try {
            server.getCommands().performPrefixedCommand(source, command);
        } catch (Exception ignored) {
        }
    }
}