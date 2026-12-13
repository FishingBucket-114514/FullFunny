package full_funny.entity;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * 黑洞的纯视觉载体。
 *
 * <p>它本身不参与任何游戏逻辑：真正的吞噬/吸引逻辑在服务端的
 * {@code IceHitProcedure.BlackHole} 里。这个实体只做一件事 —— 把
 * "我现在在哪、半径多大"同步给客户端，由 {@code BlackHoleRenderer} 画出来。
 *
 * <p>之所以需要它：黑洞原本只是一个服务端对象，客户端根本不知道它存在，
 * 所以只能靠服务端发包的粒子来表现。有了这个实体，客户端就能用渲染器画真正的几何体。
 *
 * <p>实体类型注册在 {@code FullFunnyModEntities} 的 user code block 里（MCreator
 * 重新生成代码时会保留那一段），并且用了 {@code noSave()}，所以不会残留进存档。
 */
public class BlackHoleEntity extends Entity {

    private static final EntityDataAccessor<Float> DATA_RADIUS =
            SynchedEntityData.defineId(BlackHoleEntity.class, EntityDataSerializers.FLOAT);
    /** 服务端算出的实际吸引/破坏半径（同步给客户端做视觉对齐）。 */
    private static final EntityDataAccessor<Float> DATA_REACH =
            SynchedEntityData.defineId(BlackHoleEntity.class, EntityDataSerializers.FLOAT);
    /** 被 /kill 之类要求死亡时置位：服务端看到后改为"慢慢缩到 0 再消失"。 */
    private static final EntityDataAccessor<Boolean> DATA_SHRINK_REQUESTED =
            SynchedEntityData.defineId(BlackHoleEntity.class, EntityDataSerializers.BOOLEAN);

    public BlackHoleEntity(EntityType<? extends BlackHoleEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // 默认值必须是 0：客户端是先由生成包建出实体、再收同步数据包，
        // 万一中间有一帧被渲染到，默认满半径就会闪一下"正常大小的黑洞"。
        builder.define(DATA_RADIUS, 0.0F);
        builder.define(DATA_SHRINK_REQUESTED, false);
        builder.define(DATA_REACH, 0.0F);
    }

    /** 黑洞当前半径（服务端写入 / 客户端读取）。 */
    public float getRenderRadius() {
        return this.entityData.get(DATA_RADIUS);
    }

    /** 服务端同步过来的实际吸引半径（0 = 未同步，客户端回退到公式）。 */
    public float getRenderReach() {
        return this.entityData.get(DATA_REACH);
    }

    public void setRenderReach(float reach) {
        this.entityData.set(DATA_REACH, reach);
    }

    public void setRenderRadius(float radius) {
        this.entityData.set(DATA_RADIUS, radius);
    }

    /** 是否被要求"开始收缩"（/kill 等）。 */
    public boolean isShrinkRequested() {
        return this.entityData.get(DATA_SHRINK_REQUESTED);
    }

    /**
     * ★ 黑洞不会被直接杀死：任何 kill（比如 /kill 命令）只会让它进入"收缩"状态，
     * 由服务端逻辑把半径慢慢缩到 0 再消失 —— 和寿命耗尽时的表现一致。
     *
     * <p>26.1.2：{@code Entity#kill()} 变成 {@code kill(ServerLevel)}，
     * 但本类依旧只置标志、不调用 {@code remove(...)}，语义不变。
     */
    @Override
    public void kill(ServerLevel level) {
        this.entityData.set(DATA_SHRINK_REQUESTED, true);
    }

    @Override
    public void tick() {
        // 位置由服务端的黑洞逻辑定死，这里不要重力也不要移动
        this.setDeltaMovement(0.0D, 0.0D, 0.0D);
        super.tick();
    }

    /**
     * 26.1.2：实体的存档读写从 {@code CompoundTag} 改成 {@code ValueInput} / {@code ValueOutput}
     * （结构化的值视图）。本实体没有任何要存的字段，所以两个方法仍为空 —— 行为不变。
     */
    @Override
    protected void readAdditionalSaveData(ValueInput input) {
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    /**
     * 26.1.2：{@code Entity#hurtServer(ServerLevel, DamageSource, float)} 变成了抽象方法
     * （原版把"服务端受伤"从 {@code hurt} 里抽了出来），所以必须实现。
     *
     * <p>语义与 1.21.1 完全一致：本实体是纯视觉载体、{@code isPickable()}/{@code isAttackable()}
     * 都是 false，本来就不接受任何伤害 —— 直接返回 false（没受伤）。
     */
    @Override
    public boolean hurtServer(ServerLevel level, net.minecraft.world.damagesource.DamageSource source, float damage) {
        return false;
    }

    @Override
    public boolean isAttackable() {
        return false;
    }

    /**
     * 26.1.2：{@code canBeCollidedWith()} 多了一个"对方实体"参数（{@code canBeCollidedWith(Entity)}），
     * 返回值仍然是"能不能和别的实体碰撞"，本类固定为 false 不变。
     */
    @Override
    public boolean canBeCollidedWith(Entity other) {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean isIgnoringBlockTriggers() {
        return true;
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        return distanceSqr < 192.0D * 192.0D;
    }

    // PORT-TODO(26.1.2 渲染剔除改用渲染器侧 API)：1.21.1 的 Entity#getBoundingBoxForCulling()
    //   在 26.1.2 被搬到渲染器上 —— EntityRenderer#getBoundingBoxForCulling(T entity)，
    //   实体本身已经没有这个钩子，"视觉球可能远大于碰撞箱、剔除盒必须按渲染半径算"这件事
    //   只能由 BlackHoleRenderer（客户端渲染器，F 组）override 那个方法来实现：
    //       double r = Math.max(this.getRenderRadius(), 0.5F) * 1.5D;
    //       return new AABB(x - r, y - r, z - r, x + r, y + r, z + r);
    //   本实体的半径 / 吸引半径同步逻辑不受影响。
}
