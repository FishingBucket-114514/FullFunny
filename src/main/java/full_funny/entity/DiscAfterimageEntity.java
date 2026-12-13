package full_funny.entity;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * <b>末影飞盘的「碰撞点残影」</b>（纯视觉实体，玩家要求的美化）。
 *
 * <p>末影飞盘的飞行是<b>模拟</b>出来的：{@code ThrowingDiscEntity#enderInstantFlight}
 * 一次性把整条弹射轨迹算完，本体停在出手点且隐身，只剩几簇末影粒子。玩家希望
 * 「在模拟的碰撞点处留下一个对应状态的飞盘残影」，让人能看清它到底撞过哪儿。
 *
 * <h2>为什么是实体</h2>
 * <p>和 {@link FrogTongueEntity} 同一条思路：要让所有旁观者都看到、并且和碰撞点严格
 * 对齐，最省事的就是服务端在命中点生成一个短命实体，交给原版实体追踪同步。渲染
 * 完全复用飞盘自己的物品模型（{@link #getDisc()}），所以「对应状态」天然成立 ——
 * 附魔光效 / 自定义名 / 材质贴图跟着原物品栈走，不需要另画贴图。
 *
 * <p>实体完全被动：无 AI、无重力、无碰撞、不可被攻击、不存盘（{@code noSave()}），
 * {@link #LIFE_TICKS} 刻后自行 {@code discard()}。
 */
public class DiscAfterimageEntity extends Entity {

	/** 存活刻数：5 刻 = 0.25 秒（玩家要求「消失速度快」）。 */
	public static final int LIFE_TICKS = 5;

	/** 残影要画的飞盘物品栈（决定材质 / 附魔光效 / 名字）。 */
	private static final EntityDataAccessor<ItemStack> DATA_DISC =
			SynchedEntityData.defineId(DiscAfterimageEntity.class, EntityDataSerializers.ITEM_STACK);

	/** 生成那一刻原飞盘的自转相位，让残影的朝向与「撞上去的瞬间」一致。 */
	private static final EntityDataAccessor<Integer> DATA_SPIN_SEED =
			SynchedEntityData.defineId(DiscAfterimageEntity.class, EntityDataSerializers.INT);

	public DiscAfterimageEntity(EntityType<? extends DiscAfterimageEntity> type, Level level) {
		super(type, level);
		this.setNoGravity(true);
		this.noPhysics = true;
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		builder.define(DATA_DISC, ItemStack.EMPTY);
		builder.define(DATA_SPIN_SEED, 0);
	}

	@Override
	public void tick() {
		// 纯视觉：不做任何物理；到寿命直接消失（残影不留痕）。
		super.tick();
		if (!this.level().isClientSide() && this.tickCount >= LIFE_TICKS) {
			this.discard();
		}
	}

	/** 设置这只残影画哪枚飞盘（服务端调用，同步给客户端）。 */
	public void setDisc(ItemStack stack) {
		this.entityData.set(DATA_DISC, stack == null ? ItemStack.EMPTY : stack.copy());
	}

	public ItemStack getDisc() {
		return this.entityData.get(DATA_DISC);
	}

	/** 设定自转相位种子（服务端调用）。 */
	public void setSpinSeed(int seed) {
		this.entityData.set(DATA_SPIN_SEED, seed);
	}

	public int getSpinSeed() {
		return this.entityData.get(DATA_SPIN_SEED);
	}

	// 残影不参与任何交互。
	@Override
	public boolean hurtServer(net.minecraft.server.level.ServerLevel level,
			net.minecraft.world.damagesource.DamageSource source, float amount) {
		return false;
	}

	@Override
	public boolean isPickable() {
		return false;
	}

	@Override
	public boolean canBeCollidedWith(Entity entity) {
		return false;
	}

	@Override
	public boolean isIgnoringBlockTriggers() {
		return true;
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
	}
}
