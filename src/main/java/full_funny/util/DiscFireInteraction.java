package full_funny.util;

import java.util.Optional;

import org.jspecify.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.BlockHitResult;

import net.neoforged.neoforge.event.EventHooks;

/**
 * 带<b>火焰附加</b>的飞盘与方块的交互：只做「试图激活下界传送门」和「篝火复燃」，
 * <b>不放置火方块</b>，也不额外播音效。
 *
 * <p>传送门部分严格照抄原版 {@code BaseFireBlock#onPlace} 里的那段判定：
 * 在主世界 / 下界、以命中面外侧一格为基点，算好优先轴后调用
 * {@link PortalShape#findEmptyPortalShape}，再过 NeoForge 的 {@link EventHooks#onTrySpawnPortal}，
 * 有形状才 {@code createPortalBlocks}。所以「框架满足条件、且玩家在那个面点火真能成门」
 * 完全等价于原版，不会多生成也不会漏生成；但过程里不会留下火。
 *
 * <p>篝火部分照抄原版 {@code CampfireBlock#onProjectileHit}：未点燃、没被水淹就置 {@code LIT=true}，
 * 不播音效（原版燃烧弹命中复燃也是静默的）。
 *
 * <p>飞行中的飞盘在方块射线命中处调用 {@link #onBlockHit}；跟随（环绕）飞盘没有方块射线，
 * 每刻用自己的位置调用 {@link #onOrbitTick} 做邻近篝火复燃，命中生物时再调用
 * {@link #onEntityHit} 按「目标脚下点火」补上篝火 / 传送门。三种入口都先查火焰附加等级。
 */
public final class DiscFireInteraction {

	private DiscFireInteraction() {
	}

	/** 飞行飞盘撞到方块：篝火复燃 / 在命中面外侧尝试生成传送门（不点火）。 */
	public static void onBlockHit(ServerLevel level, BlockHitResult hit, ItemStack stack,
			@Nullable Entity entity) {
		if (!hasFireAspect(level, stack)) {
			return;
		}
		BlockPos pos = hit.getBlockPos();
		BlockState state = level.getBlockState(pos);
		if (relightCampfire(level, pos, state)) {
			return;
		}
		tryPortal(level, pos, hit.getDirection(), entity);
	}

	/**
	 * 跟随飞盘<b>命中生物</b>时的火焰附加特效。
	 *
	 * <p>实体没有方块射线，所以这里按「玩家在目标脚下的方块上表面点火」结算：
	 * 目标所在格及六邻格的篝火复燃，并在目标脚下那格尝试激活下界传送门。
	 * 和 {@link #onBlockHit} 一样不留下火方块、不播音效。
	 */
	public static void onEntityHit(ServerLevel level, Entity target, ItemStack stack) {
		if (!hasFireAspect(level, stack)) {
			return;
		}
		BlockPos center = target.blockPosition();
		relightNearbyCampfires(level, center);
		tryPortal(level, center.below(), Direction.UP, target);
	}

	/** 在命中格外侧尝试生成传送门（照抄原版 BaseFireBlock#onPlace 的 portal 段）。 */
	private static void tryPortal(ServerLevel level, BlockPos pos, Direction face, @Nullable Entity entity) {
		BlockPos firePos = pos.relative(face);
		// 玩家在碰撞面点火时，火只能落在空气格上；非空气就直接跳过，和原版一致。
		if (!level.getBlockState(firePos).isAir()) {
			return;
		}
		Direction horizontal = face.getAxis().isHorizontal()
				? face
				: (entity != null ? Direction.fromYRot(entity.getYRot()) : Direction.NORTH);
		Direction.Axis axis = horizontal.getAxis().isHorizontal()
				? horizontal.getCounterClockWise().getAxis()
				: Direction.Plane.HORIZONTAL.getRandomAxis(level.getRandom());
		if (level.dimension() != Level.OVERWORLD && level.dimension() != Level.NETHER) {
			return;
		}
		Optional<PortalShape> shape = PortalShape.findEmptyPortalShape(level, firePos, axis);
		shape = EventHooks.onTrySpawnPortal(level, firePos, shape);
		shape.ifPresent(found -> found.createPortalBlocks(level));
	}

	/**
	 * 跟随飞盘每刻检查自己脚下 / 紧邻的篝火。
	 *
	 * <p>环绕体没有「撞方块」事件，按实体所在格 + 六个相邻格判定接触；
	 * 只动未点燃且没被水淹的篝火，已点燃的不会重复写方块。
	 */
	public static void onOrbitTick(ServerLevel level, BlockPos center, ItemStack stack) {
		if (!hasFireAspect(level, stack)) {
			return;
		}
		relightNearbyCampfires(level, center);
	}

	/** 自身格 + 六邻格的篝火复燃（跟随盘每刻 / 命中生物时共用）。 */
	private static void relightNearbyCampfires(ServerLevel level, BlockPos center) {
		relightCampfire(level, center, level.getBlockState(center));
		for (Direction face : Direction.values()) {
			BlockPos pos = center.relative(face);
			relightCampfire(level, pos, level.getBlockState(pos));
		}
	}

	/** 未点燃的篝火 ⇒ 置 LIT=true（和原版投射物命中一致：静默）。返回是否真的动了它。 */
	private static boolean relightCampfire(ServerLevel level, BlockPos pos, BlockState state) {
		if (!CampfireBlock.canLight(state)) {
			return false;
		}
		level.setBlock(pos, state.setValue(BlockStateProperties.LIT, true), 11);
		return true;
	}

	private static boolean hasFireAspect(ServerLevel level, ItemStack stack) {
		return DiscEnchantments.level(level.registryAccess(), stack, Enchantments.FIRE_ASPECT) > 0;
	}
}
