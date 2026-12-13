package full_funny.entity;

import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.api.distmarker.Dist;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.util.RandomSource;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import org.jspecify.annotations.Nullable;

import full_funny.procedures.IceHitProcedure;
import full_funny.procedures.IceFlyTickProcedure;
import full_funny.init.FullFunnyModEntities;

@OnlyIn(value = Dist.CLIENT, _interface = ItemSupplier.class)
public class IceEntity extends AbstractArrow implements ItemSupplier {
    public static final ItemStack PROJECTILE_ITEM = new ItemStack(Blocks.ICE);

    /**
     * 由旋风发射器射出的冰块标记（写在 {@code getPersistentData()} 里）。
     *
     * <p>发射器射出的冰弹速度由 {@link full_funny.entity.WhirlwindLauncherFiring} 每刻重写，
     * 所以它<b>不能再走玩家手扔冰块那套自己加速</b>；同时也不能让
     * {@link IceFlyTickProcedure} 在飞行时去读主人副手补 SubBlock
     * （发射器的填装物来自改装槽，副手与它无关）。
     */
    public static final String LAUNCHER_FIRED_KEY = "WhirlwindLauncherIce";

    private int knockback = 0;

    /**
     * 塞在冰块里的方块。只有同步到客户端，客户端才有办法把它渲染在冰弹内部
     * （实体持久化数据 getPersistentData() 不会发给客户端）。
     */
    private static final EntityDataAccessor<ItemStack> DATA_SUB_BLOCK =
            SynchedEntityData.defineId(IceEntity.class, EntityDataSerializers.ITEM_STACK);

    private int iceAge = 0;
    private int quickChargeLevel = 0;

    /**
     * 上一次 tick 末的速度。原来是每 tick 写进实体 NBT("CachedSpeed")，
     * 而 NeoForge 的实体持久化数据会随存档序列化 —— 既慢又会污染存档。
     */
    private double cachedSpeed = 0.0;

    public IceEntity(EntityType<? extends IceEntity> type, Level world) {
        super(type, world);
    }

    public IceEntity(EntityType<? extends IceEntity> type, double x, double y, double z, Level world, @Nullable ItemStack firedFromWeapon) {
        // 传副本：弹射物会持有并可能改动这个栈，共用一个静态实例会让所有冰弹互相污染
        super(type, x, y, z, world, PROJECTILE_ITEM.copy(), firedFromWeapon);
        if (firedFromWeapon != null)
            setKnockback(EnchantmentHelper.getItemEnchantmentLevel(world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.KNOCKBACK), firedFromWeapon));
    }

    public IceEntity(EntityType<? extends IceEntity> type, LivingEntity entity, Level world, @Nullable ItemStack firedFromWeapon) {
        super(type, entity, world, PROJECTILE_ITEM.copy(), firedFromWeapon);
        if (firedFromWeapon != null)
            setKnockback(EnchantmentHelper.getItemEnchantmentLevel(world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.KNOCKBACK), firedFromWeapon));
    }

    public void setQuickChargeLevel(int level) {
        this.quickChargeLevel = level;
    }

    /** 供 IceHitProcedure 读取，替代原来的 NBT 键 "CachedSpeed"。 */
    public double getCachedSpeed() {
        return this.cachedSpeed;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_SUB_BLOCK, ItemStack.EMPTY);
    }

    /** 塞在冰块里的方块（空栈 = 没塞东西）。 */
    public ItemStack getSubBlock() {
        return this.entityData.get(DATA_SUB_BLOCK);
    }

    /**
     * 设置塞进冰块的方块。
     * 同时写同步数据（客户端渲染内嵌物品用）和实体 NBT "SubBlock"
     * （服务端的命中判定 IceHitProcedure 沿用原来的 NBT 读取，不用改）。
     */
    public void setSubBlock(ItemStack stack) {
        ItemStack copy = stack.copy();
        this.entityData.set(DATA_SUB_BLOCK, copy);
        // 26.1.2：ItemStack#saveOptional 已移除，改用 TagValueOutput 把同一个 ItemStack 编成
        // CompoundTag 再并进实体持久化数据（键名 "SubBlock" 与结构保持不变）。
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, this.level().registryAccess());
        // 用 OPTIONAL_CODEC（空栈 ⇔ 空 compound），与旧的 saveOptional 编码格式逐字节一致
        output.store("SubBlock", ItemStack.OPTIONAL_CODEC, copy);
        this.getPersistentData().merge(output.buildResult());
    }

    @Override
    @OnlyIn(Dist.CLIENT)
    public ItemStack getItem() {
        return PROJECTILE_ITEM;
    }

    @Override
    protected ItemStack getDefaultPickupItem() {
        return new ItemStack(Blocks.ICE);
    }

    @Override
    protected void doPostHurtEffects(LivingEntity entity) {
        super.doPostHurtEffects(entity);
        entity.setArrowCount(entity.getArrowCount() - 1);
    }

    public void setKnockback(int knockback) {
        this.knockback = knockback;
    }

    @Override
    protected void doKnockback(LivingEntity livingEntity, DamageSource damageSource) {
        if (knockback > 0.0) {
            double d1 = Math.max(0.0, 1.0 - livingEntity.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
            Vec3 vec3 = this.getDeltaMovement().multiply(1.0, 0.0, 1.0).normalize().scale(knockback * 0.6 * d1);
            if (vec3.lengthSqr() > 0.0) {
                livingEntity.push(vec3.x, 0.1, vec3.z);
            }
        } else {
            super.doKnockback(livingEntity, damageSource);
        }
    }

    @Override
    public void onHitEntity(EntityHitResult entityHitResult) {
        Entity target = entityHitResult.getEntity();

        if (this.level() instanceof ServerLevel serverLevel) {
            if (hasNoteBlockPayload()) {
                BlockPos below = BlockPos.containing(target.getX(), target.getY() - 0.1, target.getZ());
                NoteBlockInstrument instrument = resolveInstrumentFromBlock(serverLevel, below);
                playInstrument(serverLevel, instrument, this.getX(), this.getY(), this.getZ());
            }
        }

        IceHitProcedure.onIceHit(this.level(), this, target, null);

        super.onHitEntity(entityHitResult);
    }

    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);

        if (this.level() instanceof ServerLevel serverLevel) {
            BlockState hitState = serverLevel.getBlockState(result.getBlockPos());
            BlockParticleOption blockDebris = new BlockParticleOption(ParticleTypes.BLOCK, hitState);
            serverLevel.sendParticles(blockDebris,
                result.getLocation().x, result.getLocation().y, result.getLocation().z,
                25, 0.3, 0.3, 0.3, 0.15);

            serverLevel.playSound(null, result.getBlockPos(),
                SoundEvents.GLASS_BREAK, SoundSource.BLOCKS, 0.8F, 1.0F);

            if (hasNoteBlockPayload()) {
                NoteBlockInstrument instrument = resolveInstrumentFromBlock(serverLevel, result.getBlockPos());
                playInstrument(serverLevel, instrument,
                    result.getLocation().x, result.getLocation().y, result.getLocation().z);
            }

            IceHitProcedure.onIceHit(this.level(), this, null, result);
        }
    }

    /**
     * ★ 冰块里塞的是不是音符盒。
     *
     * <p>以前读的是「主人的副手」，因为玩家手扔冰块时副手就是填装物；
     * 但旋风发射器的填装物来自改装槽，主人副手可能只是碰巧放着音符盒。
     * 现在统一读冰弹自己的 SubBlock —— 玩家手扔和发射器射出的冰弹都用同一份数据，
     * 命中时也不会再受主人中途换手影响。
     */
    private boolean hasNoteBlockPayload() {
        return this.getSubBlock().is(Items.NOTE_BLOCK);
    }

    /**
     * ★ 从方块状态读取乐器。
     *   有乐器 → 用原版乐器；
     *   原版无乐器（空气/水/岩浆/火/非固体） → 冰块音色 CHIME。
     */
    private NoteBlockInstrument resolveInstrumentFromBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();

        // 1) 空气类
        if (block == Blocks.AIR || block == Blocks.CAVE_AIR || block == Blocks.VOID_AIR) {
            return NoteBlockInstrument.CHIME;
        }
        // 2) 液体类
        if (block == Blocks.WATER || block == Blocks.LAVA) {
            return NoteBlockInstrument.CHIME;
        }
        // 3) 火焰类
        if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) {
            return NoteBlockInstrument.CHIME;
        }
        // 4) 非固体方块（草、花、火把、藤蔓、告示牌、雪层等）
        if (!state.isSolid()) {
            return NoteBlockInstrument.CHIME;
        }

        // 5) 其余方块：原版乐器（含草方块的 HARP）
        return state.instrument();
    }

    /**
     * ★ 播放对应乐器的随机音高
     */
    private static void playInstrument(ServerLevel level, NoteBlockInstrument instrument,
                                       double x, double y, double z) {
        for (int i = 0; i < 5; i++) {
            // 26.1.2：Level#random 字段私有化，改用 getRandom()
            float pitch = 0.5F + level.getRandom().nextFloat() * 1.5F;
            level.playSound(null, BlockPos.containing(x, y, z),
                instrument.getSoundEvent().value(), SoundSource.RECORDS,
                1.0F, pitch);
        }
    }

    @Override
    public void tick() {
        super.tick();

        // 26.1.2：AbstractArrow#inGround 字段改为 isInGround() 方法
        if (this.isInGround()) {
            this.discard();
            return;
        }

        if (!this.level().isClientSide()) {
            // 26.1.2：CompoundTag#getBoolean 返回 Optional<Boolean>，改用 getBooleanOr
            boolean launcherFired = this.getPersistentData().getBooleanOr(LAUNCHER_FIRED_KEY, false);
            if (!launcherFired && this.getOwner() != null) {
                IceFlyTickProcedure.execute(this.getOwner(), this);
            }

            this.iceAge++;

            int interval = quickChargeLevel >= 2 ? 1 : 2;
            double step = quickChargeLevel >= 2 ? 0.30 : (quickChargeLevel == 1 ? 0.20 : 0.15);

            // ★ 发射器射出的冰弹由 WhirlwindLauncherFiring 每刻重写速度：
            //   这里若再自己加速，实际位移会被发射器改回去，但 cachedSpeed 会偏高
            //   （IceHitProcedure 的伤害就是按 cachedSpeed 算的）。
            if (!launcherFired && this.iceAge % interval == 0) {
                Vec3 motion = this.getDeltaMovement();
                double speed = motion.length();

                if (speed > 0.0) {
                    double newSpeed = speed + step;
                    Vec3 newMotion = motion.normalize().scale(newSpeed);
                    this.setDeltaMovement(newMotion);
                    // 26.1.2：Entity#hasImpulse 字段改为 needsSync
                    this.needsSync = true;
                }
            }

            Vec3 cachedMotion = this.getDeltaMovement();
            this.cachedSpeed = cachedMotion.length();
        }
    }

    // 26.1.2：实体存档读写从 CompoundTag 换成 ValueOutput / ValueInput（键名、类型全部不变）
    @Override
    public void addAdditionalSaveData(ValueOutput tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("IceAge", this.iceAge);
        // 这两个字段影响飞行速度 / 命中击退，不存的话存档重载后会丢失
        tag.putInt("QuickChargeLevel", this.quickChargeLevel);
        tag.putInt("Knockback", this.knockback);
    }

    @Override
    public void readAdditionalSaveData(ValueInput tag) {
        super.readAdditionalSaveData(tag);
        // 26.1.2：getInt 返回 Optional<Integer>，改用 getIntOr（默认值 = 字段自身，等价于「没有就不改」）
        this.iceAge = tag.getIntOr("IceAge", this.iceAge);
        this.quickChargeLevel = tag.getIntOr("QuickChargeLevel", this.quickChargeLevel);
        this.knockback = tag.getIntOr("Knockback", this.knockback);
        // 同步数据不持久化，读档时从 NBT 恢复，客户端才能继续画内嵌物品
        tag.read("SubBlock", ItemStack.OPTIONAL_CODEC)
            .ifPresent(stack -> this.entityData.set(DATA_SUB_BLOCK, stack));
    }

    public static IceEntity shoot(Level world, LivingEntity entity, RandomSource source) {
        return shoot(world, entity, source, 0f, 0, 0, 0);
    }

    public static IceEntity shoot(Level world, LivingEntity entity, RandomSource source, float pullingPower) {
        return shoot(world, entity, source, pullingPower * 0f, 0, 0, 0);
    }

    public static IceEntity shoot(Level world, LivingEntity entity, RandomSource random,
                                  float power, double damage, int knockback) {
        return shoot(world, entity, random, power, damage, knockback, 0);
    }

    public static IceEntity shoot(Level world, LivingEntity entity, RandomSource random,
                                  float power, double damage, int knockback,
                                  int quickChargeLevel) {
        IceEntity entityarrow = new IceEntity(FullFunnyModEntities.ICE.get(), entity, world, null);
        entityarrow.shoot(entity.getViewVector(1).x, entity.getViewVector(1).y, entity.getViewVector(1).z, power, 0);
        entityarrow.setSilent(true);
        entityarrow.setCritArrow(false);
        entityarrow.setBaseDamage(damage);
        entityarrow.setKnockback(knockback);
        entityarrow.setQuickChargeLevel(quickChargeLevel);
        world.addFreshEntity(entityarrow);
        world.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
            // 26.1.2：ResourceLocation → Identifier；Registry#get 更名为 getValue
            BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse("item.crossbow.shoot")),
            SoundSource.PLAYERS, 1, 1f / (random.nextFloat() * 0.5f + 1) + (power / 2));
        return entityarrow;
    }

    public static IceEntity shoot(LivingEntity entity, LivingEntity target) {
        IceEntity entityarrow = new IceEntity(FullFunnyModEntities.ICE.get(), entity, entity.level(), null);
        double dx = target.getX() - entity.getX();
        double dy = target.getY() + target.getEyeHeight() - 1.1;
        double dz = target.getZ() - entity.getZ();
        entityarrow.shoot(dx, dy - entityarrow.getY() + Math.hypot(dx, dz) * 0.2F, dz, 0f * 2, 12.0F);
        entityarrow.setSilent(true);
        entityarrow.setBaseDamage(0);
        entityarrow.setKnockback(0);
        entityarrow.setCritArrow(false);
        entity.level().addFreshEntity(entityarrow);
        entity.level().playSound(null, entity.getX(), entity.getY(), entity.getZ(),
            // 26.1.2：ResourceLocation → Identifier；Registry#get 更名为 getValue
            BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse("item.crossbow.shoot")),
            SoundSource.PLAYERS, 1, 1f / (RandomSource.create().nextFloat() * 0.5f + 1));
        return entityarrow;
    }
}