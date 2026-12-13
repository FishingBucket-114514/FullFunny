package full_funny.procedures;

import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.bus.api.SubscribeEvent;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.AABB;

import full_funny.entity.OrbitingDiscEntity;
import full_funny.entity.ThrowingDiscEntity;
import full_funny.entity.WhirlwindLauncherFiring;
import full_funny.util.DiscOrbit;
import full_funny.util.SupernovaWarhammerMarks;
import full_funny.util.HeavyMaceReference;

import org.jspecify.annotations.Nullable;

/**
 * 超新星巨锤击杀生物后，清理范围内的"复制体"。
 *
 * <p>原实现由 MCreator 的嵌套条件展开而成（418 行、同一段逻辑重复 8 次），
 * 但展开后的 32 条叶子路径去重后只有下面这一张规则表。本类逐条等价重写：
 *
 * <pre>
 * 前置：击杀者主手必须是「重锤」标签的物品（{@code full_funny:heavy_maces}：
 *       超新星巨锤 / 原版重锤 / 以后加进标签的其它重锤）。
 *       主手<b>不是</b>超新星巨锤时，只有「背包里有超新星巨锤且不在冷却中」才继续
 *       （见 {@link HeavyMaceReference#borrow}）；此时用的附魔是背包里所有超新星巨锤的并集，
 *       并会让所有超新星巨锤进入「特殊效果引用冷却时间」。
 *
 * 对 256 格半径（= 32 区块直径）内的每个生物：
 *   跳过 死者本身 / 击杀者本身
 *   跳过 与死者不属于同一个标组的（见 {@link SupernovaWarhammerMarks#sharesGroup}）
 *       例外：带「界限模糊」且配置「界限模糊附魔是否无视分组 = 是」时跳过这条
 *   跳过 主人匹配情况与死者不一致的
 *   没有"界限模糊"附魔时，还必须与死者同类型（有附魔则不限类型）
 *   目标带 "Supernova Gargantuar" → 只受 最大生命/10 的魔法伤害
 *   否则                        → 击杀 + 标记 KillCopies + 僵尸击杀村民时转化为僵尸村民
 * </pre>
 *
 * <p><b>★ 标组按玩家独立</b>：死者身上保存的是「谁给它标过组」的 UUID 列表。
 * A 标组的生物只和同样带 A 的生物同组；B 标组的生物即使同类型也不会被 A 的击杀波及。
 * 没有标组的生物仍然沿用旧的「未标记组」行为。
 */
@EventBusSubscriber
public class SupernovaWarhammerKillMobProcedure {

	private static final String TAG_FRENZY = "Frenzy";
	private static final String TAG_KILL_COPIES = "KillCopies";
	private static final String TAG_GARGANTUAR = "Supernova Gargantuar";

	/** 32 个区块直径 = 512 格，等价于原来的 {@code inflate(512 / 2d)}。 */
	private static final double SCAN_RADIUS = 256.0D;

	/** 在循环外解析一次，避免每个候选实体都做一次 parse + registry 查询。 */
	private static final ResourceKey<Enchantment> BLURRY_BOUNDARIES =
			ResourceKey.create(Registries.ENCHANTMENT, Identifier.parse("full_funny:blurry_boundaries"));

	@SubscribeEvent
	public static void onEntityDeath(LivingDeathEvent event) {
		Entity dead = event.getEntity();
		if (dead == null)
			return;
		execute(dead.level(), dead.getX(), dead.getY(), dead.getZ(), dead,
				event.getSource().getEntity(), event.getSource().getDirectEntity());
	}

	public static void execute(LevelAccessor world, double x, double y, double z, Entity entity, Entity sourceentity) {
		execute(world, x, y, z, entity, sourceentity, null);
	}

	private static void execute(LevelAccessor world, double x, double y, double z,
			Entity entity, Entity sourceentity, @Nullable Entity directEntity) {
		if (entity == null)
			return;

		// 箭 / 其它弹射物的 getEntity() 可能是发射者，也可能为空；先补出真正的攻击者。
		Entity attacker = sourceentity;
		if ((attacker == null || !(attacker instanceof LivingEntity))
				&& directEntity instanceof Projectile projectile
				&& projectile.getOwner() != null) {
			attacker = projectile.getOwner();
		}

		ItemStack handWeapon = mainHand(attacker);
		// ★ 重盘砸死 = 「用重锤标签物品击杀」的等效路径。
		//   飞盘是投掷物：伤害源的 directEntity 是飞盘自己，不是玩家，原来的 melee 判定
		//   （directEntity == null || directEntity == attacker）会把它当远程直接放过 ——
		//   于是重盘明明在 full_funny:heavy_maces 标签里，却借不到超新星巨锤的连锁击杀。
		//   这里把飞盘实体自己保管的物品栈认回来（掷出时物品已从主手移走，主手可能是空的）。
		ItemStack discWeapon = discWeaponOf(directEntity, attacker);
		boolean discKill = !discWeapon.isEmpty();
		// ★ 环绕重盘击杀：环绕体自己砸死的，或重盘借给玩家的近战特殊攻击砸死的，
		//   都按「用重锤标签物品击杀」处理，允许借用背包里超新星巨锤的击杀效果。
		ItemStack orbitWeapon = orbitWeaponOf(directEntity, attacker);
		boolean orbitKill = !orbitWeapon.isEmpty();
		// 真正参与附魔 / 破甲判定的那把「重锤」：手持超新星 > 击杀用的重盘 / 环绕重盘 > 主手物品
		ItemStack effectWeapon = HeavyMaceReference.isSupernova(handWeapon) ? handWeapon
				: (discKill ? discWeapon : (orbitKill ? orbitWeapon : handWeapon));
		boolean directHammer = HeavyMaceReference.isSupernova(effectWeapon);
		boolean launcherHammer = WhirlwindLauncherFiring.isSupernovaHammerShot(directEntity);
		// ★ 借用者 = 玩家本人；被驯服的狗用重盘击杀时 = 狗的主人（ServerPlayer）。
		//   狗扔出的飞盘 owner 是狗、环绕盘的 ownerUUID 也是狗，所以伤害源 getEntity()
		//   拿到的是狗而不是玩家 —— 原来那句 instanceof ServerPlayer 会把这条路径直接挡掉。
		//   只有「已驯服 + 主人在场」才算，野生的 / 怪物阵营的生物照旧不借用。
		ServerPlayer borrower = borrowOwner(attacker);
		boolean borrowedByPet = borrower != null && !(attacker instanceof ServerPlayer);
		// ★ 「重锤」标签的效果引用：主手拿着重锤标签里不是超新星巨锤的物品（例如原版重锤）
		// 击杀生物时，只要背包里有超新星巨锤，这一次击杀就借用它的击杀效果。
		// 借不到（背包没有 / 全部在冷却中 / 借用者不是玩家也没有玩家主人）⇒ 按普通击杀处理。
		HeavyMaceReference.Merged borrowed = null;
		if (!directHammer && !launcherHammer) {
			// 玩家说的是「<b>用它</b>击杀生物」：近战、投掷重盘、环绕重盘（含重盘借给玩家的
			// 近战特殊攻击）都算；普通飞盘 / 箭 / 三叉戟 / 其它模组弹射物不算。
			boolean melee = directEntity == null || directEntity == attacker;
			if ((!melee && !discKill && !orbitKill) || !HeavyMaceReference.isHeavyMace(effectWeapon)
					|| borrower == null) {
				return;
			}
			// ★ 狗用重盘击杀：把那枚重盘的附魔也并进借用表（每种附魔取最高等级）；
			//   玩家本人用重锤 / 重盘击杀的老路径 extraWeapon 为空，行为完全不变。
			borrowed = HeavyMaceReference.borrow(borrower, borrowedByPet ? effectWeapon : null);
			if (borrowed == null) {
				return;
			}
		}

		if (attacker != null) {
			attacker.getPersistentData().putBoolean(TAG_FRENZY, true);
		}
		entity.getPersistentData().putBoolean(TAG_KILL_COPIES, true);

		// 借用成功 ⇒ 所有超新星巨锤一起进冷却（按物品类型记，一次覆盖背包里每一把）。
		// 主手直接拿超新星巨锤的击杀走 directHammer 分支，borrowed 为 null，不受这条影响。
		// ★ 狗击杀时冷却压在<b>主人</b>身上（巨锤是主人的），不是狗身上。
		if (borrowed != null && borrower != null) {
			HeavyMaceReference.startCooldown(borrower);
			// 风爆这类「命中后效果」不能在这里直接放：死亡事件发生在 target.hurt() 内部，
			// 紧随其后的 MaceItem#hurtEnemy 会把玩家 Y 速度清零，弹起会被按回去。
			// 先存单，由 EnchantmentHelperPostAttackMixin 在原版 post-attack 结算点补发。
			// ★ 投掷 / 环绕重盘击杀不经过玩家的近战 post-attack 管线：
			//   存单没人取，还会留到下一次近战误触发 —— 只在真正的近战时存单。
			//   狗的重盘击杀同样不走，所以这里也不存单。
			if (!discKill && !orbitKill) {
				HeavyMaceReference.stashPostAttack(borrower, entity, borrowed);
			}
		}

		// 击杀者就是死者本身时，只打标记不清理复制体（与原实现一致）。
		if (attacker == entity)
			return;

		Holder<Enchantment> blurryBoundaries = world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(BLURRY_BOUNDARIES);
		// 借用时用「背包里所有超新星巨锤附魔的并集，同一附魔取最高等级」：
		// 风爆 III + 另一把上的界限模糊 ⇒ 这次击杀同时有两者。
		int blurryLevel;
		if (borrowed != null) {
			blurryLevel = borrowed.level(blurryBoundaries);
		} else if (directHammer) {
			blurryLevel = effectWeapon.getEnchantmentLevel(blurryBoundaries);
		} else {
			blurryLevel = 0;
		}
		if (launcherHammer) {
			blurryLevel = Math.max(blurryLevel, WhirlwindLauncherFiring.supernovaBlurryLevel(directEntity));
		}
		boolean blurry = blurryLevel > 0;
		boolean blurryIgnoresGroups = blurry && full_funny.FullFunnyConfig.supernovaBlurryIgnoresGroups();
		sourceentity = attacker;

		EntityType<?> deadType = entity.getType();
		boolean deadOwnedByKiller = ownerOf(entity) == sourceentity;

		AABB area = new AABB(x, y, z, x, y, z).inflate(SCAN_RADIUS);
		for (LivingEntity target : world.getEntitiesOfClass(LivingEntity.class, area)) {
			if (target == entity || target == sourceentity)
				continue;
			// 默认只清理同一个 owner + 同一个命名分组的复制体；
			// 只有「界限模糊」附魔 + 配置允许时，才连带清理其它分组。
			if (!blurryIgnoresGroups && !SupernovaWarhammerMarks.sharesGroup(entity, target))
				continue;
			if ((ownerOf(target) == sourceentity) != deadOwnedByKiller)
				continue;
			if (!blurry && target.getType() != deadType)
				continue;

			if (target.getPersistentData().getBooleanOr(TAG_GARGANTUAR, false)) {
				target.hurt(target.damageSources().magic(), (float) (target.getMaxHealth() / 10.0D));
			} else {
				killCopy(world, sourceentity, target);
			}
		}
	}

	/** 击杀一个复制体，并处理僵尸系击杀村民时的僵尸村民转化。 */
	private static void killCopy(LevelAccessor world, Entity sourceentity, LivingEntity target) {
		if (target instanceof ServerPlayer player) {
			// 玩家沿用原来的指令路径，保证死亡消息等原版行为不变。
			if (!player.level().isClientSide() && player.level().getServer() != null) {
				player.level().getServer().getCommands()
						.performPrefixedCommand(new CommandSourceStack(CommandSource.NULL, player.position(), player.getRotationVector(),
								player.level() instanceof ServerLevel serverLevel ? serverLevel : null, LevelBasedPermissionSet.forLevel(PermissionLevel.OWNERS), player.getName().getString(), player.getDisplayName(), player.level().getServer(), player), "kill");
			}
		} else {
			// 原版 /kill 对非玩家实体就是 entity.kill(level)，这里省掉一次指令解析。
			if (world instanceof ServerLevel serverLevel) target.kill(serverLevel);
		}

		target.getPersistentData().putBoolean(TAG_KILL_COPIES, true);

		if (!(target instanceof Villager))
			return;
		if (!(sourceentity instanceof Husk || sourceentity instanceof Drowned || sourceentity instanceof Zombie))
			return;

		Difficulty difficulty = world.getDifficulty();
		if (difficulty == Difficulty.HARD) {
			if (world instanceof ServerLevel serverLevel)
				spawnZombieVillager(serverLevel, target);
		} else if (difficulty == Difficulty.NORMAL && Mth.nextInt(RandomSource.create(), 1, 2) == 1) {
			if (world instanceof ServerLevel serverLevel)
				spawnZombieVillager(serverLevel, target);
		}
	}

	private static void spawnZombieVillager(ServerLevel level, Entity at) {
		EntityType.ZOMBIE_VILLAGER.spawn(level, BlockPos.containing(at.getX(), at.getY(), at.getZ()), EntitySpawnReason.MOB_SUMMONED);
	}

	private static ItemStack mainHand(Entity entity) {
		return entity instanceof LivingEntity living ? living.getMainHandItem() : ItemStack.EMPTY;
	}

	/**
	 * 这次击杀的「直接实体」是不是一枚由 {@code attacker} 自己扔出的重盘；
	 * 是就把那枚飞盘自己保管的物品栈交出来，否则空栈。
	 *
	 * <p>只用 {@code getDiscStack()} 判定标签，<b>不</b>看 {@code attacker} 的主手：
	 * 掷出时那一格已经 {@code shrink(1)}，主手往往是空的 / 已经换成别的物品。
	 *
	 * <p>要求 {@code disc.getOwner() == attacker}：别人扔的飞盘砸死生物，
	 * 不会把击杀效果算到这个玩家头上。
	 */
	private static ItemStack discWeaponOf(@Nullable Entity directEntity, @Nullable Entity attacker) {
		if (attacker == null || !(directEntity instanceof ThrowingDiscEntity disc)
				|| disc.getOwner() != attacker) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = disc.getDiscStack();
		return HeavyMaceReference.isHeavyMace(stack) ? stack : ItemStack.EMPTY;
	}

	/**
	 * 这次击杀是不是由<b>环绕重盘</b>造成的；是就交出那枚重盘的物品栈。
	 *
	 * <p>覆盖两种形态：
	 * <ol>
	 *   <li>环绕体自己冲刺砸死 —— {@code directEntity} 就是 {@link OrbitingDiscEntity}；</li>
	 *   <li>重盘借给玩家的近战特殊攻击砸死 —— {@code directEntity} 是玩家，
	 *       但 {@link full_funny.entity.HeavyDiscOrbitEffects} 在同一调用栈里打上了
	 *       {@code isOrbitSmashMelee} 标记。</li>
	 * </ol>
	 *
	 * <p>两者都按「用重锤标签物品击杀」处理，允许走 {@link HeavyMaceReference#borrow}，
	 * 借用背包里超新星巨锤的击杀效果。
	 */
	private static ItemStack orbitWeaponOf(@Nullable Entity directEntity, @Nullable Entity attacker) {
		if (attacker == null) {
			return ItemStack.EMPTY;
		}
		if (directEntity instanceof OrbitingDiscEntity orbit && orbit.isOwnedBy(attacker)) {
			ItemStack stack = orbit.getStack();
			if (HeavyMaceReference.isHeavyMace(stack)) {
				return stack;
			}
		}
		if (attacker instanceof ServerPlayer player
				&& full_funny.entity.HeavyDiscOrbitEffects.isOrbitSmashMelee(player)) {
			for (OrbitingDiscEntity orbit : DiscOrbit.orbiters(player)) {
				ItemStack stack = orbit.getStack();
				if (HeavyMaceReference.isHeavyMace(stack)) {
					return stack;
				}
			}
		}
		return ItemStack.EMPTY;
	}

	private static Entity ownerOf(Entity entity) {
		return entity instanceof TamableAnimal tamable ? tamable.getOwner() : null;
	}

	/**
	 * 这次击杀要把「谁」当作借用者：玩家本人用自己；被玩家驯服的狗用重盘击杀时，
	 * 用它的主人 —— 巨锤在主人背包里，借的也是主人的效果。
	 *
	 * <p>只认「已驯服 + 主人是在场玩家」。野生生物 / 怪物阵营（骷髅、僵尸扔的重盘）
	 * 即使 owner 是个 Mob 也返回 {@code null}，绝不让怪物借到玩家的巨锤效果。
	 */
	private static @Nullable ServerPlayer borrowOwner(@Nullable Entity attacker) {
		if (attacker instanceof ServerPlayer player) {
			return player;
		}
		if (attacker instanceof TamableAnimal tamable && tamable.isTame()
				&& tamable.getOwner() instanceof ServerPlayer owner) {
			return owner;
		}
		return null;
	}
}
