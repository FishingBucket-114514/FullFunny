package full_funny.entity;

import net.minecraft.core.Direction;
import net.minecraft.core.Position;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.phys.Vec3;

import org.jspecify.annotations.Nullable;

import full_funny.init.FullFunnyModEntities;
import full_funny.util.HeavyDiscReference;

/**
 * <b>发射器发射飞盘</b>（玩家要求）。
 *
 * <p>和玩家投掷走同一套实体，两处不同：
 * <ul>
 *   <li>射程只有原射程的 {@value #DISPENSER_RANGE_SCALE} 倍（{@link ThrowingDiscEntity#setRangeScale}）；</li>
 *   <li>没有实体主人，所以记下发射器坐标作为回程目标
 *       （{@link ThrowingDiscEntity#setDispenserReturn}），飞完会飞回发射器、优先塞回它的槽位。</li>
 * </ul>
 *
 * <p>★ 旋风发射器（{@link WhirlwindLauncherFiring}）也复用 {@link #launch} 这里同一套发射逻辑，
 * 区别只在于回程目标是那台发射器<b>实体</b>（{@link ThrowingDiscEntity#setLauncherReturn}）。
 *
 * <p>注册方式见 {@code FullFunnyDispensers}。
 */
public class DiscDispenseBehavior extends DefaultDispenseItemBehavior {

	/**
	 * 共享实例：普通发射器由 {@code DispenserDiscBehaviorMixin} 直接返回它，
	 * 旋风发射器走 {@link #launch} 共用同一套发射逻辑。
	 */
	public static final DiscDispenseBehavior INSTANCE = new DiscDispenseBehavior();

	/** 发射器发射的飞盘射程倍率（玩家指定 0.25）。 */
	private static final double DISPENSER_RANGE_SCALE = 0.25D;

	/** 发射器给飞盘的初速（与原版三叉戟发射器一致）。 */
	public static final float DISPENSER_SPEED = 1.1F;

	@Override
	protected ItemStack execute(BlockSource source, ItemStack dispensed) {
		ServerLevel level = source.level();
		Direction direction = source.state().getValue(DispenserBlock.FACING);
		Position pos = DispenserBlock.getDispensePosition(source);
		Vec3 start = new Vec3(pos.x(), pos.y(), pos.z());
		Vec3 dir = new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ());

		// ★ 注意 split(1)：这一枚从发射器槽位里拿出来后由实体保管；
		//   launch 会就地扣它的耐久（扣到 0 时返回 null = 出手即碎，不生成实体）。
		ThrowingDiscEntity disc = launch(level, dispensed.split(1), start, dir);
		if (disc != null) {
			disc.setDispenserReturn(source.pos());
		}
		// ★ 打一行日志：发射器这条链路以前是「静默」的（注册事件没派发 ⇒ 行为没换 ⇒
		//   盘被当普通掉落物弹出，玩家只看到「发射器发射不了飞盘」）。
		//   现在每次发射都记下位置 / 朝向，方便一眼确认红石激活确实走到了这里。
		full_funny.FullFunnyMod.LOGGER.info(
				"[disc-dispenser] 发射飞盘：item={} pos=({}, {}, {}) dir=({}, {}, {}) 生成实体={}",
				dispensed.getItem(), start.x, start.y, start.z, dir.x, dir.y, dir.z, disc != null);
		return dispensed;
	}

	/**
	 * 共用发射入口：把一枚飞盘从 {@code pos} 沿 {@code dir} 射出去（射程 ×0.25）。
	 *
	 * <p>发射器与旋风发射器都走这里，保证两种装置的弹道、射程倍率完全一致。
	 *
	 * <h3>出手磨损（玩家要求）</h3>
	 * <p>以前只有玩家投掷（{@code ThrowingDiscItem#use}）会在出手时扣 1 点耐久，
	 * 发射器 / 旋风发射器打出去的盘<b>一次都不扣</b>，等于白嫖。现在这里补上同一条：
	 * 出手扣 1 点，扣到 0 就当空碎掉、不生成实体（与玩家投掷完全一致）。
	 *
	 * <p>飞行期的磨损（砸生物 / 砸方块）本来就走
	 * {@code ThrowingDiscEntity#wearOut}，发射器盘没有创造模式主人，照常消耗 ——
	 * 缺的只有这「出手那一下」。
	 *
	 * @param stack 已经扣好数量的那一枚（调用方负责 {@code split(1)}）；本方法会就地扣耐久
	 * @return 刚生成的飞盘实体；<b>耐久耗尽碎掉时返回 {@code null}</b>（没有实体）
	 */
	public static @Nullable ThrowingDiscEntity launch(ServerLevel level, ItemStack stack, Vec3 pos, Vec3 dir) {
		// ★ 出手磨损：与 ThrowingDiscItem#use 的「先扣耐久、扣完就碎」同一口径。
		if (stack.isDamageableItem()) {
			int nextDamage = stack.getDamageValue() + 1;
			if (nextDamage >= stack.getMaxDamage()) {
				level.playSound(null, pos.x, pos.y, pos.z,
						net.minecraft.sounds.SoundEvents.ITEM_BREAK.value(),
						net.minecraft.sounds.SoundSource.PLAYERS, 0.8F, 1.0F);
				level.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT,
						pos.x, pos.y, pos.z, 10, 0.2D, 0.2D, 0.2D, 0.1D);
				full_funny.FullFunnyMod.LOGGER.info(
						"[disc-dispenser] 飞盘出手即碎（耐久耗尽）：item={} pos=({}, {}, {})",
						stack.getItem(), pos.x, pos.y, pos.z);
				return null;
			}
			stack.setDamageValue(nextDamage);
		}

		ThrowingDiscEntity disc = new ThrowingDiscEntity(FullFunnyModEntities.THROWING_DISC.get(), level);
		disc.setDiscStack(stack);
		disc.setPos(pos.x, pos.y, pos.z);
		disc.shoot(dir.x, dir.y, dir.z, DISPENSER_SPEED, 0.0F);
		disc.setRangeScale(DISPENSER_RANGE_SCALE);
		// ★ 玩家要求「被发射器发射的重盘要走特殊飞行（爬到目标头顶再砸）」：
		//   重盘的爬升 / 俯冲寻路只认 lockedTarget，而发射器没有玩家准星 ⇒ 永远拿不到目标、
		//   只会按出手仰角平飞。这里沿<b>炮口方向</b>替它锁一只（与玩家「瞄着怪扔」同口径）。
		//   射程用这一枚盘自己的 reach()（已含 0.25 倍与寻猎），锁太远它也飞不到。
		//   ★ 只给重盘加：普通飞盘不吃 lockedTarget 的寻路，白锁上去反而会顺带
		//     放宽它们的留空时间（initHeavyMode 里按锁定距离放宽），属于没要求的改动。
		if (HeavyDiscReference.isHeavyDisc(stack)) {
			LivingEntity locked = full_funny.util.DiscTargeting.lockAlongAxis(
					level, pos, dir, disc.reach(), disc);
			if (locked != null) {
				disc.setLockedTarget(locked);
			}
		}
		if (!level.addFreshEntity(disc)) {
			// ★ 实体没能进世界（理论上不会）：退化成「把盘当普通物品弹出来」，
			//   至少不吞玩家的物品。
			full_funny.FullFunnyMod.LOGGER.warn(
					"[disc-dispenser] 飞盘实体加入世界失败，退回普通掉落物：item={}", stack.getItem());
			net.minecraft.world.entity.item.ItemEntity fallback =
					new net.minecraft.world.entity.item.ItemEntity(level, pos.x, pos.y, pos.z, stack);
			fallback.setDeltaMovement(dir.scale(DISPENSER_SPEED));
			level.addFreshEntity(fallback);
		}
		return disc;
	}
}
