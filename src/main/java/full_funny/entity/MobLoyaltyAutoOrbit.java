package full_funny.entity;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import full_funny.FullFunnyConfig;
import full_funny.FullFunnyMod;
import full_funny.util.DiscOrbit;

/**
 * <b>生物自带忠诚物品时自动进入跟随状态</b>（玩家要求）。
 *
 * <p>规则：
 * <ul>
 *   <li>只处理<b>非玩家</b>生物（玩家由自己的右键手势 / 恢复逻辑管，不在这里）；</li>
 *   <li>主手 / 副手里有带忠诚附魔的飞盘或三叉戟 ⇒ 若还没部署、且占用点数不超
 *       {@link FullFunnyConfig#maxOrbitPoints()}，就自动部署成一枚环绕体；</li>
 *   <li>被玩家驯服的狼叼盘由 {@link WolfDiscCarry} 单独管理（它会自己调
 *       {@link DiscOrbit#tryDeployForMob}），这里对已部署的物品一律跳过，不重复；</li>
 *   <li>每 20 刻检查一次即可，不需要每刻扫。</li>
 * </ul>
 */
@EventBusSubscriber(modid = FullFunnyMod.MODID)
public final class MobLoyaltyAutoOrbit {

	private MobLoyaltyAutoOrbit() {
	}

	@SubscribeEvent
	public static void onEntityTick(EntityTickEvent.Post event) {
		if (!(event.getEntity() instanceof LivingEntity owner) || owner instanceof Player) {
			return;
		}
		if (!(owner.level() instanceof ServerLevel level) || level.isClientSide()) {
			return;
		}
		if (owner.tickCount % 20 != 0) {
			return;
		}
		// ★ 玩家要求：骑在其他生物身上的单位不出现飞盘变种。
		//   生成时已挡住一次；这里再兜住「先生成、后上马」的蜘蛛骑士之类。
		if (owner instanceof net.minecraft.world.entity.Mob mounted && mounted.getVehicle() != null) {
			if (MobDiscEquipment.isArcher(mounted)) {
				MobDiscEquipment.retireArcher(mounted);
			}
			return;
		}
		ItemStack main = owner.getMainHandItem();
		ItemStack off = owner.getOffhandItem();
		// ★ 玩家要求：生物拿忠诚三叉戟 / 飞盘时，是「跟随武器」，目标跟着自己的仇恨走
		//   （环绕体打主人盯上的玩家），不能像普通投掷物那样朝玩家扔。
		//   · 飞盘：ThrowingDiscMobGoal 已在 canUse 里按忠诚排除；
		//   · 三叉戟：原版溺尸的 DrownedTridentAttackGoal 不认忠诚，这里直接移除其远程投掷 AI。
		// ★ 注意：这段必须在「已有环绕体 ⇒ return」之前执行。之前放在后面，一旦环绕体部署成功
		//   就提前 return，导致远程 AI 从未被移除 —— 溺尸因此仍能举起 / 扔出忠诚三叉戟。
		if (owner instanceof net.minecraft.world.entity.Mob mob
				&& (hasLoyaltyTrident(level, main) || hasLoyaltyTrident(level, off))) {
			removeRangedThrowGoal(mob);
		}
		// ★ 掷盘射手：区块重载会把 goalSelector <b>整个重建</b> —— 投掷 goal 丢失、
		//   原版近战 goal 重新挂回。玩家报「杀死玩家后它们彻底失去攻击能力」正是这个：
		//   飞盘掷出后主手为空 ⇒ EntityJoinLevelEvent 的 holdsDisc 判断不补投掷 goal，
		//   这里若只做 stripMeleeGoals，近战 goal 又被删掉 ⇒ 两条攻击 AI 同时没了。
		//   所以改成幂等 ensureGoal（补投掷 goal + 清近战 goal）；
		//   只有真的被缴械（飞盘被盾反 / 耐久碎）才退役并恢复近战。
		if (owner instanceof net.minecraft.world.entity.Mob mob && MobDiscEquipment.isArcher(mob)) {
			if (MobDiscEquipment.isDisarmed(mob)) {
				// ★ 缴械后不是立刻近战：先进入「待取件」状态（老盘优先、统一接触半径 4.5 格），
				//   被动等飞盘进范围就取回（不寻路、不追盘）；连续数次巡检都没盘可捡才放弃转近战。
				if (!MobDiscEquipment.isSeeking(mob)) {
					MobDiscEquipment.beginSeek(mob);
				}
				// 每次巡检都累计一次（不管有没有看得见的盘）：看得见但够不着也不能永远找下去。
				// 成功捡回时 endSeek 会把计数清零，所以正常捡盘不受影响。
				if (MobDiscEquipment.recordSeekFail(mob)) {
					MobDiscEquipment.retireArcher(mob);
				}
			} else {
				// ★ 盾反把盘打掉后，地上可能还留着一枚「自己的老盘」（带 UUID 标记）。
				//   这时 isDisarmed 常因附近另有飞行中的盘而误判为「没被缴械」，
				//   若照旧 endSeek 会把盾反瞬间设的找盘状态清掉，怪物就再也不去捡那枚盘。
				//   所以：仍处在找盘、且地上确实有自己的盘时，保持 seek 继续取件。
				boolean groundDisc = MobDiscEquipment.findGroundDisc(mob, MobDiscEquipment.searchRadius(mob)) != null;
				if (MobDiscEquipment.isSeeking(mob) && !groundDisc) {
					MobDiscEquipment.endSeek(mob);
				}
				MobDiscEquipment.ensureGoal(mob);
			}
		}
		// 已经有环绕体（狼叼盘 / 之前部署的）就不再叠。
		if (!level.getEntitiesOfClass(OrbitingDiscEntity.class, owner.getBoundingBox().inflate(64.0D),
				e -> e.isOwnedBy(owner)).isEmpty()) {
			return;
		}
		// 占用点数不能超过上限：生物这一枚按它自己的忠诚等级折算。
		int cap = FullFunnyConfig.maxOrbitPoints();
		if (cap <= 0) {
			return;
		}
		tryDeploy(level, owner, main, cap);
		tryDeploy(level, owner, off, cap);
	}

	/** 手里这一件是不是「忠诚三叉戟」（带忠诚附魔，或已部署成跟随状态）。 */
	private static boolean hasLoyaltyTrident(ServerLevel level, ItemStack stack) {
		return !stack.isEmpty() && stack.getItem() == net.minecraft.world.item.Items.TRIDENT
				&& (DiscOrbit.isDeployed(stack)
						|| DiscOrbit.loyalty(stack, level.registryAccess()) > 0);
	}

	/**
	 * 移除溺尸的「投掷三叉戟」AI（原版 {@code DrownedTridentAttackGoal}）。
	 *
	 * <p>区块重载会按构造函数重建 goalSelector，所以这里在每 20 刻巡检里反复移除，
	 * 保证拥有忠诚三叉戟的溺尸永远不进入「朝玩家扔」的形态。
	 */
	private static void removeRangedThrowGoal(net.minecraft.world.entity.Mob owner) {
		java.util.List<net.minecraft.world.entity.ai.goal.Goal> toRemove = new java.util.ArrayList<>();
		for (net.minecraft.world.entity.ai.goal.WrappedGoal wrapped : owner.goalSelector.getAvailableGoals()) {
			String name = wrapped.getGoal().getClass().getSimpleName();
			if (name.contains("TridentAttack") || name.contains("RangedAttack")) {
				toRemove.add(wrapped.getGoal());
			}
		}
		for (net.minecraft.world.entity.ai.goal.Goal goal : toRemove) {
			owner.goalSelector.removeGoal(goal);
		}
	}

	private static void tryDeploy(ServerLevel level, LivingEntity owner, ItemStack stack, int cap) {
		if (stack.isEmpty() || DiscOrbit.isDeployed(stack)) {
			return;
		}
		int loyalty = DiscOrbit.loyalty(stack, level.registryAccess());
		if (loyalty <= 0) {
			return;
		}
		// 占用点数 = 忠诚等级折算（3 / 2 / 1）；超上限就不部署。
		int cost = DiscOrbit.pointsCost(loyalty);
		if (cost > cap) {
			return;
		}
		// 再确认一次：此刻仍没有环绕体（两次 tryDeploy 之间可能刚部署了一枚）。
		if (!level.getEntitiesOfClass(OrbitingDiscEntity.class, owner.getBoundingBox().inflate(64.0D),
				e -> e.isOwnedBy(owner)).isEmpty()) {
			return;
		}
		DiscOrbit.tryDeployForMob(level, owner, stack);
	}
}
